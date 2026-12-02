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

    private var screen: androidx.compose.runtime.MutableState<(@androidx.compose.runtime.Composable () -> Unit)>? = null

    /** Renders [content] (several shots in one test swap the screen shown). */
    private fun shoot(name: String, content: @androidx.compose.runtime.Composable () -> Unit) {
        val current = screen
        if (current == null) {
            val state = androidx.compose.runtime.mutableStateOf(content)
            screen = state
            compose.setContent { AssistTheme { AppBackground(Modifier.fillMaxSize()) { androidx.compose.runtime.key(state.value) { state.value() } } } }
        } else current.value = content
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

    private fun techAndExpert(): Pair<AssistViewModel, AssistViewModel>? {
        val tech = vm()
        if (tech.isExpertApp) return null
        waitFor { tech.snapshot.value != null }
        tech.startOwnerSession(asTablet = false, code = null)
        waitFor { tech.session.value?.connection == com.spatialremoteassist.app.net.Connection.CONNECTED }
        val code = tech.session.value!!.code
        val port = tech.session.value!!.port
        val expert = vm()
        expert.joinAsExpert(code, "Expert", manualAddress = "127.0.0.1:$port")
        waitFor { expert.session.value?.state?.participants?.size == 2 && tech.expertOnline.value }
        return tech to expert
    }

    private fun AssistViewModel.g() = guidance.value!!

    /** Both devices hold exactly the same guidance (the host's copy is the truth). */
    private fun assertSameView(tech: AssistViewModel, expert: AssistViewModel) {
        waitFor { tech.guidance.value?.version == expert.guidance.value?.version }
        val t = tech.g(); val e = expert.g()
        assertEquals(t.version, e.version)
        assertEquals(t.status, e.status)
        assertEquals(t.stepIndex, e.stepIndex)
        assertEquals(t.pushId, e.pushId)
        assertEquals(t.confirmedSteps, e.confirmedSteps)
    }

    /**
     * The core of remote assistance over a real local session: the expert marks the problem and
     * sends one step at a time; the technician accepts it, the AR plays it, they report it done;
     * the expert (or the robot's own check) confirms, then sends the next step.
     */
    @Test
    @Config(qualifiers = "w1280dp-h800dp-mdpi")
    fun expertPushesStepsTechnicianConfirms() {
        val (tech, expert) = techAndExpert() ?: return assumeTrue(false)

        // The expert's tap lands on the bumper. With an expert in the session, the technician
        // isn't offered steps of their own: the expert leads.
        tech.markOnRobot(com.spatialremoteassist.core.model.RobotPart.BUMPER.local, "Cable here")
        assertEquals(null, tech.guideOffer.value)
        waitFor { expert.session.value?.state?.annotations?.isNotEmpty() == true }

        // Step 1: pushed, but nothing plays until the technician accepts.
        expert.pushStep("clear-obstruction", 0)
        waitFor { tech.guidance.value?.status == com.spatialremoteassist.core.session.GuideStatus.PUSHED }
        assertEquals(null, tech.fix.value)
        shoot("7-technician-step-offer") { ArDiagnosisScreen(tech) {} }
        tech.acceptStep()
        waitFor { tech.fix.value != null && expert.guidance.value?.status == com.spatialremoteassist.core.session.GuideStatus.IN_PROGRESS }
        assertEquals("Inspect the marked area", tech.fix.value!!.step.title)
        assertSameView(tech, expert)
        val v = tech.g().version
        tech.acceptStep() // a double tap is refused: nothing changes
        pump(1_500)
        assertEquals(com.spatialremoteassist.core.session.GuideStatus.IN_PROGRESS, tech.g().status)
        assertEquals(v, tech.g().version)
        tech.stepDone()
        waitFor { expert.guidance.value?.status == com.spatialremoteassist.core.session.GuideStatus.DONE }
        shoot("8-expert-confirms-step") { SessionDashboardScreen(expert) {} }
        expert.confirmStep()
        waitFor { tech.guidance.value?.status == com.spatialremoteassist.core.session.GuideStatus.CONFIRMED }
        assertEquals(setOf(0), tech.g().confirmedSteps.toSet())

        // Step 2: the technician says "Not now", the expert sends it again.
        expert.pushNextStep()
        waitFor { tech.guidance.value?.stepIndex == 1 && tech.guidance.value?.status == com.spatialremoteassist.core.session.GuideStatus.PUSHED }
        tech.declineStep()
        waitFor { expert.guidance.value?.status == com.spatialremoteassist.core.session.GuideStatus.DECLINED }
        val declined = expert.g().pushId
        expert.repeatStep()
        waitFor { tech.guidance.value?.status == com.spatialremoteassist.core.session.GuideStatus.PUSHED && tech.guidance.value?.pushId != declined }
        tech.acceptStep()
        waitFor { tech.guidance.value?.status == com.spatialremoteassist.core.session.GuideStatus.IN_PROGRESS }
        assertEquals("Remove the obstruction", tech.fix.value!!.step.title)
        tech.stepNeedHelp()
        waitFor { expert.guidance.value?.status == com.spatialremoteassist.core.session.GuideStatus.NEEDS_HELP }
        tech.stepDone()
        waitFor { expert.guidance.value?.status == com.spatialremoteassist.core.session.GuideStatus.DONE }
        expert.confirmStep()
        waitFor { tech.guidance.value?.status == com.spatialremoteassist.core.session.GuideStatus.CONFIRMED }

        assertEquals(1, expert.session.value!!.state.annotations.size) // still needed until the fix is verified
        // Step 3 the robot can check itself: restarting it confirms the fix, no expert tap needed.
        expert.pushNextStep()
        waitFor { tech.guidance.value?.stepIndex == 2 && tech.guidance.value?.status == com.spatialremoteassist.core.session.GuideStatus.PUSHED }
        tech.acceptStep()
        waitFor { tech.guidance.value?.status == com.spatialremoteassist.core.session.GuideStatus.IN_PROGRESS }
        tech.stepDone()
        waitFor(30_000) { expert.guidance.value?.status == com.spatialremoteassist.core.session.GuideStatus.CONFIRMED && expert.guidance.value?.stepIndex == 2 }
        assertEquals(com.spatialremoteassist.core.session.GuideStatus.CONFIRMED, expert.g().status)
        assertEquals(setOf(0, 1, 2), expert.g().confirmedSteps.toSet())
        assertSameView(tech, expert)
        assertTrue(expert.g().log.any { it.text.contains("robot", ignoreCase = true) })
        // Fixed and re-tested: the expert's marks are gone from both screens.
        waitFor { tech.session.value?.state?.annotations?.isEmpty() == true && expert.session.value?.state?.annotations?.isEmpty() == true }
        assertTrue(tech.session.value!!.state.annotations.isEmpty() && tech.session.value!!.state.sketches.isEmpty())
        assertTrue(expert.session.value!!.state.annotations.isEmpty() && expert.session.value!!.state.sketches.isEmpty())
        shoot("9-expert-all-steps-done") { SessionDashboardScreen(expert) {} }
        expert.leaveSession(); tech.leaveSession()
    }

    /**
     * The expert's phone goes to sleep mid-repair: the technician sees "waiting for the expert",
     * can still finish the step they're on, and when the expert's screen comes back on their
     * app rejoins by itself and shows the same state, ready to confirm.
     */
    @Test
    @Config(qualifiers = "w1280dp-h800dp-mdpi")
    fun expertScreenOffTechnicianWaitsThenResyncs() {
        val (tech, expert) = techAndExpert() ?: return assumeTrue(false)
        expert.pushStep("clear-obstruction", 0)
        waitFor { tech.guidance.value?.status == com.spatialremoteassist.core.session.GuideStatus.PUSHED }
        tech.acceptStep()
        waitFor { expert.guidance.value?.status == com.spatialremoteassist.core.session.GuideStatus.IN_PROGRESS }

        expert.simulateNetworkLoss()
        waitFor { !tech.expertOnline.value }
        assertTrue(!tech.expertOnline.value)
        assertEquals(com.spatialremoteassist.app.net.Connection.RECONNECTING, expert.session.value?.connection)
        // The technician finishes the step while the expert is away.
        tech.stepDone()
        waitFor { tech.guidance.value?.status == com.spatialremoteassist.core.session.GuideStatus.DONE }
        shoot("10-technician-waits-for-expert") { ArDiagnosisScreen(tech) {} }
        pump(3_000)
        assertEquals(com.spatialremoteassist.app.net.Connection.RECONNECTING, expert.session.value?.connection)

        // Screen back on.
        expert.onAppResumed()
        waitFor { expert.session.value?.connection == com.spatialremoteassist.app.net.Connection.CONNECTED && tech.expertOnline.value }
        assertTrue(tech.expertOnline.value)
        waitFor { expert.guidance.value?.status == com.spatialremoteassist.core.session.GuideStatus.DONE }
        assertSameView(tech, expert)
        assertEquals(null, expert.error.value)
        expert.confirmStep()
        waitFor { tech.guidance.value?.status == com.spatialremoteassist.core.session.GuideStatus.CONFIRMED }
        expert.pushNextStep()
        waitFor { tech.guidance.value?.stepIndex == 1 }
        assertSameView(tech, expert)
        expert.leaveSession(); tech.leaveSession()
    }

    @Test
    fun expertHome() {
        val vm = vm()
        assumeTrue(vm.isExpertApp)
        shoot("6-expert-home") { HomeScreen(vm) {} }
    }
}
