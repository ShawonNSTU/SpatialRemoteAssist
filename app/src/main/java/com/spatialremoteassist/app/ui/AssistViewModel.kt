package com.spatialremoteassist.app.ui

import android.Manifest
import android.app.Application
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import com.spatialremoteassist.app.call.CallState
import com.spatialremoteassist.app.call.LiveCall
import com.spatialremoteassist.core.ar.ArMath
import com.spatialremoteassist.core.session.Envelope
import com.spatialremoteassist.core.session.ReportWriter
import com.spatialremoteassist.core.session.ScreenPt
import com.spatialremoteassist.core.session.ServiceReport
import com.spatialremoteassist.core.session.SessionEvent
import com.spatialremoteassist.core.session.Sketch
import com.spatialremoteassist.core.session.SketchKind
import com.spatialremoteassist.core.virtual.VirtualFault
import com.spatialremoteassist.app.report.ReportStore
import com.spatialremoteassist.core.session.RtcKind
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.spatialremoteassist.app.AppConfig
import com.spatialremoteassist.app.AppGraph
import com.spatialremoteassist.app.SessionEndpoint
import com.spatialremoteassist.app.SessionNotFound
import com.spatialremoteassist.app.SpatialRemoteAssistApp
import com.spatialremoteassist.app.net.Connection
import com.spatialremoteassist.app.net.SessionClient
import com.spatialremoteassist.core.diagnosis.Diagnosis
import com.spatialremoteassist.core.diagnosis.DiagnosisEngine
import com.spatialremoteassist.core.guide.FixStatus
import com.spatialremoteassist.core.guide.GuidedFixSession
import com.spatialremoteassist.core.guide.GuidedFixState
import com.spatialremoteassist.core.guide.RepairProcedures
import com.spatialremoteassist.core.guide.RobotOrientation
import com.spatialremoteassist.core.model.RobotPart
import com.spatialremoteassist.core.model.RobotSnapshot
import com.spatialremoteassist.core.model.Vec3
import com.spatialremoteassist.core.replay.StuckSpot
import com.spatialremoteassist.core.replay.StuckSpotAnalyzer
import com.spatialremoteassist.core.session.Annotation
import com.spatialremoteassist.core.session.ExpertAction
import com.spatialremoteassist.core.session.Participant
import com.spatialremoteassist.core.session.Role
import com.spatialremoteassist.core.session.GuidanceState
import com.spatialremoteassist.core.session.GuideStatus
import com.spatialremoteassist.core.guide.OwnerAction
import com.spatialremoteassist.core.session.GuideCommand
import com.spatialremoteassist.core.session.SessionMessage
import com.spatialremoteassist.core.session.SessionState
import com.spatialremoteassist.core.smartthings.RobotCommand
import com.spatialremoteassist.core.sound.SoundAnalyzer
import com.spatialremoteassist.core.sound.SoundCheckResult
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.UUID

sealed interface SoundCheckUi {
    data object Idle : SoundCheckUi
    data object Recording : SoundCheckUi
    data class Done(val result: SoundCheckResult) : SoundCheckUi
    data class Failed(val message: String) : SoundCheckUi
}

data class SessionUi(
    val code: String,
    /** This device's Wi-Fi address when it hosts the session, for typing in if discovery is blocked. */
    val address: String?,
    val me: Participant,
    val connection: Connection,
    val state: SessionState,
    /** Port of the session hosted on this device, if it hosts one. */
    val port: Int? = null,
)

class AssistViewModel(app: Application) : AndroidViewModel(app) {
    private val graph: AppGraph = (app as SpatialRemoteAssistApp).graph
    private val engine = DiagnosisEngine()
    val deviceMode = graph.mode

    private val _role = MutableStateFlow(Role.OWNER_PHONE)
    val role: StateFlow<Role> = _role.asStateFlow()

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    // ---- robot (owner devices talk to the robot; the expert sees it through the session) ----

    private val _ownSnapshot = MutableStateFlow<RobotSnapshot?>(null)
    private var pollJob: Job? = null

    private val _sound = MutableStateFlow<SoundCheckUi>(SoundCheckUi.Idle)
    val sound: StateFlow<SoundCheckUi> = _sound.asStateFlow()

    private val _session = MutableStateFlow<SessionClient?>(null)
    private val _endpoint = MutableStateFlow<SessionEndpoint?>(null)
    private val _joining = MutableStateFlow(false)
    val joining: StateFlow<Boolean> = _joining.asStateFlow()
    val isExpertApp = AppConfig.isExpert

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val session: StateFlow<SessionUi?> = _session.flatMapLatest { client ->
        if (client == null) flowOf(null)
        else combine(client.connection, client.state) { c, s ->
            SessionUi(_endpoint.value?.code.orEmpty(), _endpoint.value?.shareAddress, client.me, c, s, _endpoint.value?.port)
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val snapshot: StateFlow<RobotSnapshot?> = combine(_ownSnapshot, session, _role) { own, s, role ->
        if (role == Role.EXPERT) s?.state?.telemetry else own ?: s?.state?.telemetry
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val diagnosis: StateFlow<Diagnosis?> = combine(snapshot, _sound, session, _role) { snap, sound, s, role ->
        if (role == Role.EXPERT || snap == null) s?.state?.diagnosis
        else engine.diagnose(snap, (sound as? SoundCheckUi.Done)?.result)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val stuckSpots: StateFlow<List<StuckSpot>> = snapshot.map { s -> s?.let { StuckSpotAnalyzer.analyze(it.stuckEvents) }.orEmpty() }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    // ---- expert-led guidance (shared state; see core GuidanceState) ----

    /** The session's guidance: the step the expert pushed and where it stands. */
    val guidance: StateFlow<GuidanceState?> = session.map { it?.state?.guidance }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** Is an expert in the session right now (the technician waits while they reconnect). */
    val expertOnline: StateFlow<Boolean> = session.map { s -> s?.state?.participants?.any { it.role == Role.EXPERT } == true }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    private val _guideSending = MutableStateFlow(false)
    /** A guidance command is on its way (not yet applied by the host). */
    val guideSending: StateFlow<Boolean> = _guideSending.asStateFlow()
    private val _guideNoResponse = MutableStateFlow(false)
    /** A command wasn't confirmed by the host after several tries. */
    val guideNoResponse: StateFlow<Boolean> = _guideNoResponse.asStateFlow()

    /** Sends a guidance command and retries (same id, so at most once) until the host has it. */
    private var lastGuideCommand: String? = null

    private fun sendGuideCommand(cmd: GuideCommand) {
        val client = _session.value ?: return
        lastGuideCommand = cmd.id
        _guideSending.value = true
        _guideNoResponse.value = false
        client.send(SessionMessage.Guide(cmd))
        viewModelScope.launch {
            repeat(6) {
                kotlinx.coroutines.delay(2_500)
                if (cmd.id in client.state.value.guidance.handled) {
                    if (lastGuideCommand == cmd.id) _guideSending.value = false
                    return@launch
                }
                if (client.connection.value == Connection.CONNECTED) client.send(SessionMessage.Guide(cmd))
            }
            if (lastGuideCommand == cmd.id) {
                _guideSending.value = false
                _guideNoResponse.value = cmd.id !in client.state.value.guidance.handled
            }
        }
    }

    private fun newId() = UUID.randomUUID().toString()

    // Expert
    fun pushStep(procedureId: String, stepIndex: Int) = sendGuideCommand(GuideCommand.Push(newId(), procedureId, stepIndex))
    fun confirmStep() { guidance.value?.pushId?.let { sendGuideCommand(GuideCommand.Confirm(newId(), it)) } }
    fun repeatStep() { guidance.value?.let { g -> g.procedureId?.let { pushStep(it, g.stepIndex) } } }
    fun pushNextStep() {
        val g = guidance.value ?: return
        val id = g.procedureId ?: return
        val count = RepairProcedures.byId(id)?.steps?.size ?: return
        if (g.stepIndex + 1 < count) pushStep(id, g.stepIndex + 1)
    }
    fun stopGuidance() = sendGuideCommand(GuideCommand.Stop(newId()))

    // Technician
    fun acceptStep() { guidance.value?.pushId?.let { sendGuideCommand(GuideCommand.Accept(newId(), it)) } }
    fun declineStep() { guidance.value?.pushId?.let { sendGuideCommand(GuideCommand.Decline(newId(), it)) } }
    fun stepDone() { guidance.value?.pushId?.let { sendGuideCommand(GuideCommand.Done(newId(), it)) } }
    fun stepNeedHelp() { guidance.value?.pushId?.let { sendGuideCommand(GuideCommand.NeedHelp(newId(), it)) } }

    private var checkedPush: String? = null
    private var actedPush: String? = null
    private var loggedGuideEvents = 0

    /** Technician devices follow the shared guidance: AR plays the accepted step; robot checks run here. */
    private fun followGuidance(g: GuidanceState?) {
        if (_role.value == Role.EXPERT || g == null) return
        // Audit trail into this device's timeline (and so the resolution report).
        if (_role.value == Role.OWNER_PHONE && g.log.size != loggedGuideEvents) {
            g.log.drop(loggedGuideEvents.coerceAtMost(g.log.size)).forEach { log(it.text) }
            loggedGuideEvents = g.log.size
        }
        val procedure = g.procedureId?.let { RepairProcedures.byId(it) }
        val playing = g.status in setOf(GuideStatus.IN_PROGRESS, GuideStatus.DONE, GuideStatus.NEEDS_HELP, GuideStatus.CHECKING, GuideStatus.CHECK_FAILED, GuideStatus.CONFIRMED)
        if (procedure == null || !playing) {
            if (g.procedureId != null) _fix.value = null
            return
        }
        val f = _fix.value
        if (f == null || f.state.value.procedure.id != procedure.id) {
            _fix.value = GuidedFixSession(procedure, graph.gateway, graph.world).also { it.goTo(g.stepIndex) }
        } else if (f.state.value.stepIndex != g.stepIndex) f.goTo(g.stepIndex)
        // The technician says the step is done: record what they did to the robot (e.g. cleared
        // the obstruction), once per push, before any robot check runs.
        if (_role.value == Role.OWNER_PHONE && g.status in setOf(GuideStatus.DONE, GuideStatus.CHECKING) && actedPush != g.pushId) {
            actedPush = g.pushId
            val step = procedure.steps.getOrNull(g.stepIndex)
            when (step?.ownerAction) {
                OwnerAction.SERVICE_PART -> runCatching { graph.world.ownerServiced(step.part) }
                OwnerAction.REPLACE_PART -> runCatching { graph.world.ownerReplaced(step.part) }
                else -> Unit
            }
        }
        // Steps the robot can check: the phone runs the robot's self-test and reports the result.
        if (g.status == GuideStatus.CHECKING && _role.value == Role.OWNER_PHONE && checkedPush != g.pushId) {
            checkedPush = g.pushId
            val push = g.pushId ?: return
            viewModelScope.launch {
                // The step's own action was recorded above, so the check only runs the robot test.
                val session = GuidedFixSession(procedure, graph.gateway, com.spatialremoteassist.core.guide.RealWorld).also { it.goTo(g.stepIndex) }
                session.completeCurrentStep()
                val after = session.state.value
                val passed = after.status == FixStatus.DONE || after.stepIndex > g.stepIndex
                sendGuideCommand(GuideCommand.RobotCheck(newId(), push, passed, after.message.orEmpty()))
            }
        }
    }

    /** Test hook: this device loses its network the way a phone does when the screen goes off. */
    @androidx.annotation.VisibleForTesting
    fun simulateNetworkLoss() { _session.value?.simulateNetworkLoss() }

    /** The app came back from screen-off: restore the session link and the live video. */
    fun onAppResumed() {
        val client = _session.value ?: return
        client.reconnectNow()
        if (_role.value == Role.EXPERT) {
            _videoGeneration.value++
            val c = _call.value
            if (c == null || c.state.value != CallState.LIVE) client.send(SessionMessage.CallRequest)
        }
    }

    private val _videoGeneration = MutableStateFlow(0)
    /** Bumped when the expert's video view must be rebuilt (after screen-off). */
    val videoGeneration: StateFlow<Int> = _videoGeneration.asStateFlow()

    // ---- guided fix ----

    private val _fix = MutableStateFlow<GuidedFixSession?>(null)

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val fix: StateFlow<GuidedFixState?> = _fix.flatMapLatest { it?.state ?: flowOf(null) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** How the robot is lying right now, as the AR view should show it. */
    val orientation: StateFlow<RobotOrientation> = combine(fix, session, _role) { f, s, role ->
        when {
            f != null -> displayedOrientation(f)
            role != Role.OWNER_PHONE -> s?.state?.robotOrientation ?: RobotOrientation.UPRIGHT
            else -> RobotOrientation.UPRIGHT
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, RobotOrientation.UPRIGHT)

    private val _lastResult = MutableStateFlow<String?>(null)
    val lastResult: StateFlow<String?> = _lastResult.asStateFlow()

    init {
        if (!isExpertApp) startPolling()
        viewModelScope.launch {
            guidance.collect { g ->
                // A command that arrived late (queued while offline) clears the "no answer" note.
                if (g != null && lastGuideCommand in g.handled) { _guideNoResponse.value = false; _guideSending.value = false }
                runCatching { followGuidance(g) }
            }
        }
        // Call watchdog (technician's phone): keep the expert's live video up through drops.
        viewModelScope.launch {
            var lostSince = 0L
            while (true) {
                kotlinx.coroutines.delay(3_000)
                val client = _session.value ?: continue
                if (_role.value != Role.OWNER_PHONE || client.connection.value != Connection.CONNECTED) continue
                val expert = client.state.value.participants.firstOrNull { it.role == Role.EXPERT } ?: continue
                val c = _call.value
                val healthy = c != null && c.remoteId == expert.id && c.state.value == CallState.LIVE
                if (healthy) { lostSince = 0L; continue }
                if (lostSince == 0L) lostSince = System.currentTimeMillis()
                if (System.currentTimeMillis() - lostSince > 8_000) { lostSince = 0L; callExpert(expert.id, force = true) }
            }
        }
        // Frozen-video watchdog (expert): live but no new frame for 4 s means a stuck encoder or
        // decoder; ask the technician's phone for a fresh call (at most every 10 s).
        viewModelScope.launch {
            var lastAsk = 0L
            while (true) {
                kotlinx.coroutines.delay(1_000)
                if (_role.value != Role.EXPERT) continue
                val client = _session.value ?: continue
                val c = _call.value ?: continue
                if (client.connection.value != Connection.CONNECTED || !c.videoStalled(4_000)) continue
                val now = System.currentTimeMillis()
                if (now - lastAsk < 10_000) continue
                lastAsk = now
                android.util.Log.w("LiveCall", "Video frozen: asking for a fresh call")
                client.send(SessionMessage.CallRequest)
            }
        }
        // Owner devices mirror their view of the robot into the session.
        viewModelScope.launch {
            _ownSnapshot.filterNotNull().collect { s ->
                if (_role.value != Role.EXPERT) _session.value?.send(SessionMessage.Telemetry(s.copy(path = s.path.takeLast(150))))
            }
        }
        viewModelScope.launch {
            diagnosis.filterNotNull().map { it }.distinctUntilChanged { a, b -> a.headline == b.headline && a.causes.map { it.percent } == b.causes.map { it.percent } }
                .collect { d -> if (_role.value != Role.EXPERT) _session.value?.send(SessionMessage.DiagnosisShared(d)) }
        }
        viewModelScope.launch {
            var last: GuidedFixState? = null
            fix.filterNotNull().distinctUntilChanged { a, b -> a.stepIndex == b.stepIndex && a.status == b.status && a.procedure.id == b.procedure.id }
                .collect { f ->
                    _session.value?.send(SessionMessage.StepSync(f.procedure.id, f.stepIndex, f.status))
                    val prev = last
                    if (prev != null && prev.procedure.id == f.procedure.id) {
                        if (f.stepIndex > prev.stepIndex) log("Done: ${prev.step.title.lowercase().replaceFirstChar { it.uppercase() }}")
                        if (f.status == FixStatus.DONE && prev.status != FixStatus.DONE) {
                            log("Done: ${f.step.title.lowercase().replaceFirstChar { it.uppercase() }}")
                            if (f.step.verification == com.spatialremoteassist.core.guide.Verification.DEVICE_RESTART) log("Robot restarted and is cleaning normally")
                            else log("${f.procedure.title}: robot check passed")
                            // Fixed and re-tested on the technician's own: clear the problem marks everywhere.
                            if (_role.value == Role.OWNER_PHONE && guidance.value?.active != true) {
                                val st = _session.value?.state?.value
                                if (st != null && (st.annotations.isNotEmpty() || st.sketches.isNotEmpty())) {
                                    _session.value?.send(SessionMessage.ClearAnnotations)
                                    log("Fix verified: problem marks cleared")
                                }
                            }
                        }
                        if (f.status == FixStatus.RETRY && prev.status != FixStatus.RETRY) log("Check failed: ${f.message ?: ""}")
                    }
                    last = f
                }
        }
        viewModelScope.launch {
            orientation.collect { o -> if (_role.value == Role.OWNER_PHONE) _session.value?.send(SessionMessage.RobotPlaced(o)) }
        }
    }

    private fun startPolling() {
        pollJob?.cancel()
        pollJob = viewModelScope.launch {
            graph.gateway.observe(2_000)
                .catch { e -> _error.value = "Can't reach the robot: ${e.message}"; delay(5_000); startPolling() }
                .collect { _ownSnapshot.value = it; _error.value = null }
        }
    }

    fun dismissError() { _error.value = null }

    // ---- guided fix ----

    fun startGuidedFix() {
        val id = diagnosis.value?.primary?.cause?.procedureId ?: return
        startGuide(id)
    }

    // ---- step-by-step AR guidance, started by the technician or sent by the expert ----

    private val _guideOffer = MutableStateFlow<RobotPart?>(null)
    /** A part the expert just marked, with a procedure the technician can follow ("Show me how"). */
    val guideOffer: StateFlow<RobotPart?> = _guideOffer.asStateFlow()
    private val _guideNotice = MutableStateFlow<String?>(null)
    /** A short notice when the expert sends guidance. */
    val guideNotice: StateFlow<String?> = _guideNotice.asStateFlow()

    fun startGuide(procedureId: String, byExpert: Boolean = false) {
        val procedure = RepairProcedures.byId(procedureId) ?: return
        _fix.value = GuidedFixSession(procedure, graph.gateway, graph.world)
        _guideOffer.value = null
        log(if (byExpert) "Expert sent step-by-step AR guidance: ${procedure.title}" else "Started AR guidance: ${procedure.title}")
        if (byExpert) {
            _guideNotice.value = "Expert: follow the AR steps to ${procedure.title.lowercase()}"
            viewModelScope.launch { kotlinx.coroutines.delay(6_000); _guideNotice.value = null }
        }
    }

    fun acceptGuideOffer() {
        val part = _guideOffer.value ?: return
        RepairProcedures.forPart(part)?.let { startGuide(it.id) }
    }

    fun dismissGuideOffer() { _guideOffer.value = null }

    /** Expert: guide the technician through [procedureId] in their AR view. */
    fun sendGuide(procedureId: String, part: RobotPart? = null) {
        _session.value?.send(SessionMessage.GuideRequest(procedureId, part))
    }

    fun completeStep() { _fix.value?.let { f -> viewModelScope.launch { f.completeCurrentStep() } } }
    fun previousStep() { _fix.value?.back() }

    fun closeFix() {
        if (_fix.value?.state?.value?.status == FixStatus.DONE) _sound.value = SoundCheckUi.Idle
        _fix.value = null
    }

    // ---- sound check ----

    fun runSoundCheck() {
        if (_sound.value == SoundCheckUi.Recording) return
        _sound.value = SoundCheckUi.Recording
        viewModelScope.launch {
            _sound.value = runCatching {
                // Spin the brush so there is something to hear.
                runCatching { graph.gateway.send(RobotCommand.RunSelfTest(RobotPart.MAIN_BRUSH)) }
                val (pcm, rate) = graph.audio.record(3f)
                SoundCheckUi.Done(SoundAnalyzer.analyze(pcm, rate))
            }.getOrElse { SoundCheckUi.Failed(it.message ?: "Recording failed") }
        }
    }

    val soundNeedsMic: Boolean get() = graph.audio.needsMicPermission

    // ---- robot commands from the owner's own screens ----

    fun command(cmd: RobotCommand, okText: String) {
        viewModelScope.launch {
            val r = runCatching { graph.gateway.send(cmd) }.getOrNull()
            _lastResult.value = if (r?.accepted == true) okText else "The robot didn't accept that (${r?.message ?: "no reply"})"
        }
    }

    fun clearLastResult() { _lastResult.value = null }
    fun showMessage(text: String) { _lastResult.value = text }

    // ---- remote session ----

    /** Owner: start a new session ([code] null) or join one as the guide screen. */
    fun startOwnerSession(asTablet: Boolean, code: String?, manualAddress: String? = null) {
        _role.value = if (asTablet) Role.OWNER_TABLET else Role.OWNER_PHONE
        if (!asTablet && code == null) {
            sessionStartMs = System.currentTimeMillis()
            snapshot.value?.let { s ->
                issueAtStart = if (s.error.code.isBlank()) "Checked on request" else "Robot stopped while cleaning (Error ${s.error.code}: ${s.error.title})"
            }
            causeAtStart = diagnosis.value?.primary?.cause?.title
            log("Expert assistance requested")
        }
        open(Participant(UUID.randomUUID().toString(), _role.value, "Owner")) {
            if (code == null) graph.hostSession() else graph.locateSession(code, manualAddress)
        }
    }

    fun joinAsExpert(code: String, name: String, manualAddress: String? = null) {
        _role.value = Role.EXPERT
        open(Participant(UUID.randomUUID().toString(), Role.EXPERT, name.ifBlank { "Expert" })) {
            graph.locateSession(code, manualAddress)
        }
    }

    private fun open(me: Participant, endpoint: suspend () -> SessionEndpoint) {
        if (_joining.value) return
        _joining.value = true
        viewModelScope.launch {
            try {
                val e = endpoint()
                _endpoint.value = e
                connect(e, me)
            } catch (t: Throwable) {
                _error.value = (t as? SessionNotFound)?.message ?: "Couldn't start the session: ${t.message}"
            } finally {
                _joining.value = false
            }
        }
    }

    private fun connect(endpoint: SessionEndpoint, me: Participant) {
        _session.value?.close()
        val client = graph.relay.connect(endpoint.baseWsUrl, endpoint.code, me)
        _session.value = client
        // Start listening before the socket opens so no early request is missed.
        viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            client.incoming.collect { e ->
                val m = e.message
                if (m is SessionMessage.ExpertRequest && isDeviceHost(client.state.value)) handleExpertRequest(m)
                if (m is SessionMessage.ActionResult) _lastResult.value = m.text
                if (m is SessionMessage.StepSync && _role.value == Role.OWNER_PHONE) {
                    _fix.value?.let { f -> if (f.state.value.procedure.id == m.procedureId && f.state.value.stepIndex != m.stepIndex) f.goTo(m.stepIndex) }
                }
                // One bad message must never take the app down.
                runCatching { onSessionMessage(e) }.onFailure { android.util.Log.e("Session", "Couldn't handle ${e.message::class.simpleName}", it) }
            }
        }
        viewModelScope.launch {
            combine(client.connection, client.closeReason) { c, r -> c to r }.collect { (c, reason) ->
                // A dropped link is restored automatically; only a real end is an error.
                if (_session.value === client && c == Connection.DISCONNECTED && reason != null) _error.value = "Session disconnected: $reason"
                if (c == Connection.CONNECTED && _error.value?.startsWith("Session disconnected") == true) _error.value = null
            }
        }
        client.open()
        // Owner devices share the current state as soon as they join.
        if (me.role != Role.EXPERT) {
            _ownSnapshot.value?.let { client.send(SessionMessage.Telemetry(it.copy(path = it.path.takeLast(150)))) }
            diagnosis.value?.let { client.send(SessionMessage.DiagnosisShared(it)) }
            if (me.role == Role.OWNER_PHONE) client.send(SessionMessage.RobotPlaced(orientation.value))
        }
    }

    // ---- live video call (owner's phone sends its AR view; the expert watches and taps) ----

    private val _call = MutableStateFlow<LiveCall?>(null)
    val call: StateFlow<LiveCall?> = _call.asStateFlow()
    private val _markRequests = MutableSharedFlow<SessionMessage.MarkRequest>(extraBufferCapacity = 16)
    /** Expert taps on the video, for the AR view to turn into marks. */
    val markRequests: SharedFlow<SessionMessage.MarkRequest> = _markRequests.asSharedFlow()

    private val expertsSeen = HashSet<String>()

    private fun onSessionMessage(e: Envelope) {
        val client = _session.value ?: return
        when (val m = e.message) {
            is SessionMessage.Sync -> if (_role.value == Role.OWNER_PHONE) {
                m.state.participants.firstOrNull { it.role == Role.EXPERT }?.let { callExpert(it.id) }
            }
            is SessionMessage.Join -> if (_role.value == Role.OWNER_PHONE && m.participant.role == Role.EXPERT) {
                val rejoin = expertsSeen.contains(m.participant.id)
                expertsSeen += m.participant.id
                log(if (rejoin) "Expert ${m.participant.name} reconnected" else "Expert ${m.participant.name} joined and viewed the live AR video")
                // A rejoining expert has a fresh connection: always start a new call.
                callExpert(m.participant.id, force = rejoin)
            }
            SessionMessage.CallRequest -> if (_role.value == Role.OWNER_PHONE) callExpert(e.from, force = true)
            is SessionMessage.Leave -> if (_call.value?.remoteId == m.participantId) endCall(notify = false)
            is SessionMessage.MarkRequest -> if (_role.value == Role.OWNER_PHONE) _markRequests.tryEmit(m)
            is SessionMessage.GuideRequest -> if (_role.value == Role.OWNER_PHONE) startGuide(m.procedureId, byExpert = true)
            is SessionMessage.SketchRequest -> if (_role.value == Role.OWNER_PHONE) {
                sketchAuthors[m.id] = e.from
                _sketchRequests.tryEmit(m)
            }
            is SessionMessage.ReportShared -> if (_role.value == Role.EXPERT) _receivedReport.value = m.report
            is SessionMessage.RtcSignal -> if (m.to == client.me.id) {
                when {
                    m.kind == RtcKind.HANGUP -> if (_call.value?.remoteId == e.from) endCall(notify = false)
                    _role.value == Role.EXPERT && m.kind == RtcKind.OFFER -> {
                        endCall(notify = false)
                        newCall(e.from, sender = false)?.let { c -> runCatching { c.onSignal(m) }.onFailure { onCallError(it) } }
                    }
                    _call.value?.remoteId == e.from -> runCatching { _call.value?.onSignal(m) }.onFailure { onCallError(it) }
                }
            }
            else -> Unit
        }
    }

    /** Starts the video call; a failure is reported, never allowed to close the app. */
    private fun newCall(remoteId: String, sender: Boolean): LiveCall? = try {
        val ctx = getApplication<Application>()
        val mic = ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        LiveCall(ctx, remoteId, sender, withAudio = mic, signal = { s -> _session.value?.send(s) }).also { _call.value = it }
    } catch (t: Throwable) {
        android.util.Log.e("LiveCall", "Video call failed to start", t)
        _error.value = "Live video couldn't start: ${t.message ?: t.javaClass.simpleName}. Marks and voice-free guidance still work."
        null
    }

    private fun callExpert(expertId: String, force: Boolean = false) {
        if (!force && _call.value?.remoteId == expertId && _call.value?.state?.value != CallState.ENDED) return
        endCall(notify = false)
        newCall(expertId, sender = true)?.let { c -> runCatching { c.start() }.onFailure { onCallError(it) } }
    }

    private fun onCallError(t: Throwable) {
        android.util.Log.e("LiveCall", "Video call error", t)
        _error.value = "Live video problem: ${t.message ?: t.javaClass.simpleName}"
    }

    private fun endCall(notify: Boolean) {
        runCatching { _call.value?.close(notify) }
        _call.value = null
    }

    /** Expert: tap on the live video at (u, v), 0..1. */
    fun requestMark(u: Float, v: Float, label: String) {
        _session.value?.send(SessionMessage.MarkRequest(u, v, label))
    }

    /** Owner's AR view found the robot spot under an expert's tap. */
    fun markOnRobot(point: Vec3, label: String) {
        val part = ArMath.nearestPart(point, orientation.value)
        annotate(point, part, label)
        log("Expert marked \"$label\"${part?.let { " on the ${it.displayName.lowercase()}" } ?: ""}")
        // Offer the steps for the marked part (unless a repair is already being guided).
        // Without an expert in the session; with one, the expert sends the steps.
        if (part != null && _fix.value == null && !expertOnline.value && RepairProcedures.forPart(part) != null) _guideOffer.value = part
    }

    // ---- expert drawings ----

    private val sketchAuthors = java.util.concurrent.ConcurrentHashMap<String, String>()
    private val _sketchRequests = MutableSharedFlow<SessionMessage.SketchRequest>(extraBufferCapacity = 16)
    /** Expert drawings on the video, for the AR view to pin in the room. */
    val sketchRequests: SharedFlow<SessionMessage.SketchRequest> = _sketchRequests.asSharedFlow()

    /** Expert: send a drawing made on the live video (points 0..1 in the video frame). */
    fun requestSketch(kind: SketchKind, points: List<ScreenPt>, colorArgb: Long) {
        val frameId = _call.value?.overlay?.value?.frameId ?: 0L
        _session.value?.send(SessionMessage.SketchRequest(UUID.randomUUID().toString(), kind, points, frameId, colorArgb))
    }

    /** Owner's AR view pinned a drawing in the room: share it so every device has it. */
    fun placeSketch(sketch: Sketch) {
        val author = sketchAuthors.remove(sketch.id) ?: ""
        _session.value?.send(SessionMessage.SketchPlaced(sketch.copy(authorId = author)))
        val where = "on ${sketch.surface.ifBlank { "the floor" }}"
        val what = when (sketch.kind) {
            SketchKind.CIRCLE -> "circled an area"
            SketchKind.ARROW -> "drew an arrow"
            SketchKind.FREEHAND -> "drew a mark"
        }
        log("Expert $what $where")
    }

    /** The phone couldn't find a real surface under an expert's drawing. */
    fun sketchMissed() {
        val text = "Couldn't pin that drawing: no surface found there yet. Move the phone slowly over the area."
        _lastResult.value = text
        _session.value?.send(SessionMessage.Chat(text))
    }

    /** Expert: remove their most recent drawing. */
    fun undoSketch() {
        val client = _session.value ?: return
        client.state.value.sketches.lastOrNull()?.let { client.send(SessionMessage.RemoveSketch(it.id)) }
    }

    // ---- the simulated issue (step 1 of the demo) ----

    private val _scenario = MutableStateFlow(graph.virtualRobot?.fault ?: VirtualFault.NONE)
    val scenario: StateFlow<VirtualFault> = _scenario.asStateFlow()
    private val _driveReset = MutableStateFlow(0)
    /** Bumps when a new scenario starts, so the AR robot goes back to its start. */
    val driveReset: StateFlow<Int> = _driveReset.asStateFlow()
    val canPickScenario: Boolean get() = graph.virtualRobot != null

    private val _virtualModel = MutableStateFlow(false)
    /** False: AR aligns to the real robot in the room. True: a 3D robot is drawn (no robot available). */
    val virtualModel: StateFlow<Boolean> = _virtualModel.asStateFlow()
    fun setVirtualModel(on: Boolean) { _virtualModel.value = on }

    private val _showAllLabels = MutableStateFlow(false)
    val showAllLabels: StateFlow<Boolean> = _showAllLabels.asStateFlow()
    fun toggleAllLabels() { _showAllLabels.value = !_showAllLabels.value }

    fun selectScenario(fault: VirtualFault) {
        val robot = graph.virtualRobot ?: return
        robot.reset(fault)
        _scenario.value = fault
        _fix.value = null
        _sound.value = SoundCheckUi.Idle
        _driveReset.value++
        events.clear()
        viewModelScope.launch { runCatching { _ownSnapshot.value = graph.gateway.fetchSnapshot() } }
    }

    // ---- session timeline and resolution note (step 8) ----

    private val events = java.util.Collections.synchronizedList(ArrayList<SessionEvent>())
    private var sessionStartMs = 0L
    private var issueAtStart: String? = null
    private var causeAtStart: String? = null
    private val reports = ReportStore(app)

    private fun log(text: String) {
        if (_role.value == Role.EXPERT) return
        events += SessionEvent(System.currentTimeMillis(), text)
    }

    private val _reportDraft = MutableStateFlow<ServiceReport?>(null)
    /** The note being reviewed at the end of a session. */
    val reportDraft: StateFlow<ServiceReport?> = _reportDraft.asStateFlow()
    private val _receivedReport = MutableStateFlow<ServiceReport?>(null)
    /** Expert: the technician's saved note. */
    val receivedReport: StateFlow<ServiceReport?> = _receivedReport.asStateFlow()
    private val _savedReports = MutableStateFlow<List<ServiceReport>>(emptyList())
    val savedReports: StateFlow<List<ServiceReport>> = _savedReports.asStateFlow()

    fun refreshReports() { _savedReports.value = runCatching { reports.list() }.getOrDefault(emptyList()) }
    fun shareIntent(r: ServiceReport) = reports.shareIntent(r)
    fun snapshotFileFor(id: String) = reports.snapshotFile(id)

    /** Technician: end the session and draft the resolution note from what happened. */
    fun endSession(reportId: String) {
        val snap = snapshot.value
        val d = diagnosis.value
        val resolved = snap != null && snap.error == com.spatialremoteassist.core.model.RobotError.NONE
        val expert = _session.value?.state?.value?.participants?.firstOrNull { it.role == Role.EXPERT }?.name
        if (resolved && events.none { it.text.startsWith("Robot restarted") }) log("Robot checked: operating normally")
        _reportDraft.value = ReportWriter.draft(
            id = reportId,
            startedAtMs = if (sessionStartMs > 0) sessionStartMs else events.firstOrNull()?.atMs ?: System.currentTimeMillis(),
            endedAtMs = System.currentTimeMillis(),
            robot = snap?.label ?: "Robot vacuum",
            location = snap?.room ?: "",
            issue = issueAtStart ?: snap?.let { if (it.error.code.isBlank()) "Checked on request" else "Robot stopped while cleaning (Error ${it.error.code}: ${it.error.title})" } ?: "",
            cause = causeAtStart ?: d?.primary?.cause?.title ?: "Not identified",
            events = events.toList(),
            resolved = resolved,
            expert = expert,
        )
    }

    fun saveReport(note: String) {
        val r = _reportDraft.value?.copy(note = note.trim()) ?: return
        runCatching { reports.save(r) }
        _session.value?.send(SessionMessage.ReportShared(r))
        _reportDraft.value = null
        refreshReports()
        _lastResult.value = "Resolution note saved"
        viewModelScope.launch { delay(600); leaveSession(); events.clear(); sessionStartMs = 0; issueAtStart = null; causeAtStart = null }
    }

    fun cancelReport() { _reportDraft.value = null }
    fun dismissReceivedReport() { _receivedReport.value = null }

    fun leaveSession() {
        endCall(notify = true)
        _session.value?.close()
        _session.value = null
        _endpoint.value = null
        graph.stopHosting()
        _role.value = Role.OWNER_PHONE
    }

    /** The phone runs expert requests on the robot; a tablet does when no phone is in the session. */
    private fun isDeviceHost(state: SessionState): Boolean = when (_role.value) {
        Role.OWNER_PHONE -> true
        Role.OWNER_TABLET -> state.participants.none { it.role == Role.OWNER_PHONE }
        Role.EXPERT -> false
    }

    private suspend fun handleExpertRequest(m: SessionMessage.ExpertRequest) {
        val client = _session.value ?: return
        val (cmd, ok) = when (m.action) {
            ExpertAction.RUN_SELF_TEST -> RobotCommand.RunSelfTest(m.part ?: RobotPart.MAIN_BRUSH) to "Self-test started on the robot"
            ExpertAction.CLEAR_ERROR -> RobotCommand.ClearError to "Error cleared"
            ExpertAction.INSTALL_FIRMWARE -> RobotCommand.InstallFirmware to "Firmware update started"
            ExpertAction.OFFER_REPLACEMENT_PART -> {
                val text = "Expert offered a replacement ${(m.part ?: RobotPart.MAIN_BRUSH).displayName.lowercase()}"
                _lastResult.value = text
                client.send(SessionMessage.ActionResult(m.action, true, "Offer shown to the owner"))
                return
            }
        }
        val r = runCatching { graph.gateway.send(cmd) }.getOrNull()
        val accepted = r?.accepted == true
        val text = if (accepted) ok else "Robot refused: ${r?.message ?: "no reply"}"
        _lastResult.value = "Expert: $text"
        log("Expert ran on the robot: ${text.replaceFirstChar { it.lowercase() }}")
        client.send(SessionMessage.ActionResult(m.action, accepted, text))
    }

    fun expertRequest(action: ExpertAction, part: RobotPart? = null) {
        _session.value?.send(SessionMessage.ExpertRequest(action, part))
    }

    fun annotate(point: Vec3, part: RobotPart?, label: String) {
        val client = _session.value ?: return
        client.send(SessionMessage.Annotate(Annotation(UUID.randomUUID().toString(), client.me.id, point, part, label)))
    }

    fun clearAnnotations() { _session.value?.send(SessionMessage.ClearAnnotations) }

    fun chat(text: String) { if (text.isNotBlank()) _session.value?.send(SessionMessage.Chat(text.trim())) }

    override fun onCleared() {
        endCall(notify = true)
        _session.value?.close()
        super.onCleared()
    }

    companion object {
        /**
         * Steps that ask the owner to turn the robot over still show it the way it is lying
         * now; the next step shows the result.
         */
        fun displayedOrientation(f: GuidedFixState): RobotOrientation {
            val step = f.step
            if (f.status == FixStatus.DONE) return RobotOrientation.UPRIGHT
            return if (step.cue == com.spatialremoteassist.core.guide.ArCue.FLIP_ROBOT) {
                if (step.orientation == RobotOrientation.FLIPPED) RobotOrientation.UPRIGHT else RobotOrientation.FLIPPED
            } else step.orientation
        }
    }
}
