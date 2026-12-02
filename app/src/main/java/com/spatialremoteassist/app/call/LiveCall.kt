package com.spatialremoteassist.app.call

import android.content.Context
import android.media.AudioManager
import com.spatialremoteassist.core.session.OverlayPacket
import com.spatialremoteassist.core.session.RtcKind
import com.spatialremoteassist.core.session.SessionMessage
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.webrtc.AudioSource
import org.webrtc.AudioTrack
import org.webrtc.DataChannel
import org.webrtc.DefaultVideoDecoderFactory
import org.webrtc.DefaultVideoEncoderFactory
import org.webrtc.EglBase
import org.webrtc.IceCandidate
import org.webrtc.JavaI420Buffer
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpReceiver
import org.webrtc.RtpTransceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.VideoFrame
import org.webrtc.VideoSource
import org.webrtc.VideoTrack
import org.webrtc.YuvHelper
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** Receives the rendered AR view (camera plus 3D robot), top-down RGBA, from the GL thread. */
fun interface ArFrameSink {
    fun onFrame(rgba: ByteBuffer, width: Int, height: Int, timestampNs: Long)
}

enum class CallState { CONNECTING, LIVE, ENDED }

/** Shared WebRTC objects; created once per process. */
object Rtc {
    val eglBase: EglBase by lazy { EglBase.create() }
    @Volatile private var factory: PeerConnectionFactory? = null

    fun factory(context: Context): PeerConnectionFactory = factory ?: synchronized(this) {
        factory ?: run {
            PeerConnectionFactory.initialize(
                PeerConnectionFactory.InitializationOptions.builder(context.applicationContext).createInitializationOptions(),
            )
            PeerConnectionFactory.builder()
                .setVideoEncoderFactory(DefaultVideoEncoderFactory(eglBase.eglBaseContext, true, true))
                .setVideoDecoderFactory(DefaultVideoDecoderFactory(eglBase.eglBaseContext))
                .createPeerConnectionFactory()
                .also { factory = it }
        }
    }
}

/**
 * Live video and voice between the owner's phone and the expert.
 *
 * The owner ([sender] = true) sends what its AR view renders, voice, and an overlay data
 * channel carrying the AR labels; the expert receives the video and labels and sends voice.
 * Signalling goes through the session ([signal]); on the same Wi-Fi no STUN/TURN server is needed.
 */
class LiveCall(
    context: Context,
    val remoteId: String,
    private val sender: Boolean,
    private val withAudio: Boolean,
    private val signal: (SessionMessage.RtcSignal) -> Unit,
    iceServers: List<String> = emptyList(),
) {
    private val appContext = context.applicationContext
    private val factory = Rtc.factory(appContext)
    private val worker = Executors.newSingleThreadExecutor()
    private val converting = AtomicBoolean(false)
    private var frameCopy: ByteBuffer? = null

    /**
     * Every use of the WebRTC objects runs on this one thread, in order, and never after the call
     * is closed: WebRTC callbacks arrive on its own threads, and touching a disposed connection
     * from one of them crashes the app.
     */
    private val rtc = Executors.newSingleThreadExecutor { r -> Thread(r, "live-call") }
    @Volatile private var closed = false

    private fun onRtc(block: () -> Unit) {
        if (closed) return
        try {
            rtc.execute { if (!closed) runCatching(block).onFailure { android.util.Log.w("LiveCall", "Call step failed", it) } }
        } catch (_: java.util.concurrent.RejectedExecutionException) { }
    }
    private val pendingIce = ArrayList<IceCandidate>()
    private var remoteDescriptionSet = false

    private val _state = MutableStateFlow(CallState.CONNECTING)
    val state: StateFlow<CallState> = _state.asStateFlow()
    private val _remoteVideo = MutableStateFlow<VideoTrack?>(null)
    val remoteVideo: StateFlow<VideoTrack?> = _remoteVideo.asStateFlow()
    @Volatile private var lastFrameMs = 0L
    @Volatile private var liveSinceMs = 0L
    private val frameCounter = org.webrtc.VideoSink { lastFrameMs = System.currentTimeMillis() }

    /**
     * Expert only: the video has frozen (live, but no frame for [ms]), so the caller can ask for
     * a fresh call. Covers a stuck encoder or decoder, which WebRTC doesn't report.
     */
    fun videoStalled(ms: Long): Boolean {
        if (sender || closed || _state.value != CallState.LIVE) return false
        val since = maxOf(lastFrameMs, liveSinceMs)
        return since > 0 && System.currentTimeMillis() - since > ms
    }

    private fun watchFrames(track: VideoTrack) {
        if (_remoteVideo.value === track) return
        runCatching { _remoteVideo.value?.removeSink(frameCounter) }
        runCatching { track.addSink(frameCounter) }
        _remoteVideo.value = track
    }

    private val _overlay = MutableStateFlow<OverlayPacket?>(null)
    val overlay: StateFlow<OverlayPacket?> = _overlay.asStateFlow()

    // Declared before init {}, which mutes the mic: Kotlin initialises properties in order.
    private val _muted = MutableStateFlow(true)
    /** Starts muted: in a same-room demo two phones on speaker would howl. */
    val muted: StateFlow<Boolean> = _muted.asStateFlow()
    val hasAudio: Boolean get() = audioTrack != null

    private var videoSource: VideoSource? = null
    private var videoTrack: VideoTrack? = null
    private var videoSender: org.webrtc.RtpSender? = null
    private var audioSource: AudioSource? = null
    private var audioTrack: AudioTrack? = null
    private var dataChannel: DataChannel? = null

    private val peer: PeerConnection = factory.createPeerConnection(
        PeerConnection.RTCConfiguration(iceServers.map { PeerConnection.IceServer.builder(it).createIceServer() }).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
        },
        object : PeerConnection.Observer {
            override fun onSignalingChange(state: PeerConnection.SignalingState) = Unit
            override fun onIceConnectionChange(state: PeerConnection.IceConnectionState) {
                _state.value = when (state) {
                    PeerConnection.IceConnectionState.CONNECTED, PeerConnection.IceConnectionState.COMPLETED -> {
                        if (_state.value != CallState.LIVE) liveSinceMs = System.currentTimeMillis()
                        CallState.LIVE
                    }
                    PeerConnection.IceConnectionState.FAILED, PeerConnection.IceConnectionState.CLOSED -> CallState.ENDED
                    // Link lost (screen-off, Wi-Fi hiccup): not live; the phone restarts the call if it stays lost.
                    PeerConnection.IceConnectionState.DISCONNECTED -> CallState.CONNECTING
                    else -> _state.value
                }
            }
            override fun onIceConnectionReceivingChange(receiving: Boolean) = Unit
            override fun onIceGatheringChange(state: PeerConnection.IceGatheringState) = Unit
            override fun onIceCandidate(c: IceCandidate) {
                if (!closed) signal(SessionMessage.RtcSignal(remoteId, RtcKind.ICE, c.sdp, c.sdpMid, c.sdpMLineIndex))
            }
            override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>) = Unit
            override fun onAddStream(stream: MediaStream) = Unit
            override fun onRemoveStream(stream: MediaStream) = Unit
            override fun onDataChannel(channel: DataChannel) { if (!sender) listen(channel) }
            override fun onRenegotiationNeeded() = Unit
            override fun onAddTrack(receiver: RtpReceiver, streams: Array<out MediaStream>) {
                if (!closed) (runCatching { receiver.track() }.getOrNull() as? VideoTrack)?.let { watchFrames(it) }
            }
            override fun onTrack(transceiver: RtpTransceiver) {
                if (!closed) (runCatching { transceiver.receiver.track() }.getOrNull() as? VideoTrack)?.let { watchFrames(it) }
            }
        },
    ) ?: error("Couldn't create the video connection")

    init {
        if (withAudio) {
            audioSource = factory.createAudioSource(MediaConstraints())
            audioTrack = factory.createAudioTrack("voice", audioSource).also { peer.addTrack(it, listOf("arcare")) }
        }
        if (sender) {
            videoSource = factory.createVideoSource(false).also { it.capturerObserver.onCapturerStarted(true) }
            videoTrack = factory.createVideoTrack("ar-view", videoSource).also { videoSender = peer.addTrack(it, listOf("arcare")) }
            tuneVideoSender()
            dataChannel = peer.createDataChannel("overlay", DataChannel.Init().apply { ordered = false; maxRetransmits = 0 })
        }
        if (withAudio) useSpeakerphone(true)
        setMuted(true)
    }

    fun setMuted(muted: Boolean) {
        _muted.value = muted
        onRtc { audioTrack?.setEnabled(!muted) }
    }

    /** Owner only: sends an offer to [remoteId]. */
    fun start() {
        check(sender)
        onRtc {
            peer.createOffer(object : SdpAdapter() {
                override fun onCreateSuccess(sdp: SessionDescription) = onRtc {
                    val hq = SessionDescription(sdp.type, VideoQuality.munge(sdp.description))
                    peer.setLocalDescription(object : SdpAdapter() { override fun onSetSuccess() = onRtc { tuneVideoSender() } }, hq)
                    signal(SessionMessage.RtcSignal(remoteId, RtcKind.OFFER, hq.description))
                }
            }, MediaConstraints())
        }
    }

    fun onSignal(s: SessionMessage.RtcSignal) {
        if (s.kind == RtcKind.HANGUP) { close(notify = false); return }
        onRtc {
            when (s.kind) {
                RtcKind.OFFER -> peer.setRemoteDescription(object : SdpAdapter() {
                    override fun onSetSuccess() = onRtc {
                        flushIce()
                        peer.createAnswer(object : SdpAdapter() {
                            override fun onCreateSuccess(sdp: SessionDescription) = onRtc {
                                val hq = SessionDescription(sdp.type, VideoQuality.munge(sdp.description))
                                peer.setLocalDescription(SdpAdapter(), hq)
                                signal(SessionMessage.RtcSignal(remoteId, RtcKind.ANSWER, hq.description))
                            }
                        }, MediaConstraints())
                    }
                }, SessionDescription(SessionDescription.Type.OFFER, VideoQuality.munge(s.sdp)))
                // The answer's codec settings decide the sender's bitrate: high quality even if the
                // other side runs an older app.
                RtcKind.ANSWER -> peer.setRemoteDescription(object : SdpAdapter() {
                    override fun onSetSuccess() = onRtc { flushIce(); tuneVideoSender() }
                }, SessionDescription(SessionDescription.Type.ANSWER, VideoQuality.munge(s.sdp)))
                RtcKind.ICE -> {
                    val c = IceCandidate(s.sdpMid, s.sdpMLineIndex, s.sdp)
                    if (remoteDescriptionSet) peer.addIceCandidate(c) else pendingIce += c
                }
                RtcKind.HANGUP -> Unit
            }
        }
    }

    /** Sender only: a sharp AR view from the first second (high start and ceiling bitrates). */
    private fun tuneVideoSender() {
        val sender = videoSender ?: return
        runCatching {
            val params = sender.parameters
            // Balanced: on a weak link or a busy phone it eases off a little instead of freezing
            // (keeping full resolution at any cost dropped the frame rate to almost nothing).
            params.degradationPreference = org.webrtc.RtpParameters.DegradationPreference.BALANCED
            params.encodings.forEach { e ->
                e.maxBitrateBps = VideoQuality.MAX_KBPS * 1000
                e.minBitrateBps = VideoQuality.MIN_KBPS * 1000
                e.maxFramerate = VideoQuality.FPS
                e.scaleResolutionDownBy = 1.0
                e.networkPriority = 3 // high
                e.bitratePriority = 4.0
            }
            sender.setParameters(params)
        }.onFailure { android.util.Log.w("LiveCall", "Couldn't tune video", it) }
    }

    /** Runs on the call thread only. */
    private fun flushIce() {
        remoteDescriptionSet = true
        pendingIce.forEach { peer.addIceCandidate(it) }
        pendingIce.clear()
    }

    /** Owner only: the AR view for the video. Drops frames while the previous one is still converting. */
    val frameSink = ArFrameSink { rgba, width, height, timestampNs ->
        if (closed) return@ArFrameSink
        val observer = videoSource?.capturerObserver ?: return@ArFrameSink
        if (!converting.compareAndSet(false, true)) return@ArFrameSink
        // One reusable copy: only one frame is ever in flight.
        val copy = frameCopy?.takeIf { it.capacity() == rgba.remaining() }
            ?: ByteBuffer.allocateDirect(rgba.remaining()).also { frameCopy = it }
        copy.clear(); copy.put(rgba); copy.flip()
        try { worker.execute {
            try {
                if (closed || videoSource == null) return@execute
                val i420 = JavaI420Buffer.allocate(width, height)
                YuvHelper.ABGRToI420(
                    copy, width * 4,
                    i420.dataY, i420.strideY, i420.dataU, i420.strideU, i420.dataV, i420.strideV,
                    width, height,
                )
                val frame = VideoFrame(i420, 0, timestampNs)
                observer.onFrameCaptured(frame)
                frame.release()
            } catch (t: Throwable) {
                // A dropped frame is fine; a crash on this thread would close the app.
                android.util.Log.w("LiveCall", "Frame dropped", t)
            } finally {
                converting.set(false)
            }
        } } catch (_: java.util.concurrent.RejectedExecutionException) {
            converting.set(false) // the call just ended
        }
    }

    /** Owner only: AR labels for the expert's view. */
    fun sendOverlay(packet: OverlayPacket) {
        if (closed) return
        val bytes = packet.encode().toByteArray(StandardCharsets.UTF_8)
        onRtc {
            val dc = dataChannel ?: return@onRtc
            if (dc.state() == DataChannel.State.OPEN) dc.send(DataChannel.Buffer(ByteBuffer.wrap(bytes), false))
        }
    }

    private fun listen(channel: DataChannel) {
        channel.registerObserver(object : DataChannel.Observer {
            override fun onBufferedAmountChange(previous: Long) = Unit
            override fun onStateChange() = Unit
            override fun onMessage(buffer: DataChannel.Buffer) {
                val bytes = ByteArray(buffer.data.remaining()).also { buffer.data.get(it) }
                OverlayPacket.decode(String(bytes, StandardCharsets.UTF_8))?.let { _overlay.value = it }
            }
        })
    }

    fun close(notify: Boolean = true) {
        synchronized(this) {
            if (closed) return
            if (notify) runCatching { signal(SessionMessage.RtcSignal(remoteId, RtcKind.HANGUP, "")) }
            closed = true
        }
        _state.value = CallState.ENDED
        runCatching { _remoteVideo.value?.removeSink(frameCounter) }
        _remoteVideo.value = null
        // Tear down on the call thread, after anything already queued, once the last frame is done.
        try {
            rtc.execute {
                worker.shutdown()
                runCatching { worker.awaitTermination(1, TimeUnit.SECONDS) }
                runCatching { dataChannel?.unregisterObserver() }
                runCatching { dataChannel?.dispose() }
                runCatching { peer.dispose() }
                runCatching { videoSource?.dispose() }
                runCatching { audioSource?.dispose() }
                videoSource = null
                audioSource = null
                dataChannel = null
                if (withAudio) runCatching { useSpeakerphone(false) }
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) { }
        rtc.shutdown()
    }

    @Suppress("DEPRECATION")
    private fun useSpeakerphone(on: Boolean) {
        val am = appContext.getSystemService(AudioManager::class.java) ?: return
        am.mode = if (on) AudioManager.MODE_IN_COMMUNICATION else AudioManager.MODE_NORMAL
        am.isSpeakerphoneOn = on
    }

    private open class SdpAdapter : SdpObserver {
        override fun onCreateSuccess(sdp: SessionDescription) = Unit
        override fun onSetSuccess() = Unit
        override fun onCreateFailure(error: String?) = Unit
        override fun onSetFailure(error: String?) = Unit
    }
}

/**
 * Video quality for the expert's view. WebRTC's defaults start a call at about 300 kbps and
 * soften the picture before anything else when bandwidth is uncertain; on a shared Wi-Fi that's
 * a blurry view of small parts and screws. These settings stream the AR view at 720p-size
 * frames and start at 1.5 Mbps, up to 4 Mbps, while still adapting to the network.
 */
object VideoQuality {
    const val START_KBPS = 1_500
    const val MIN_KBPS = 300
    const val MAX_KBPS = 4_000
    const val FPS = 20
    /**
     * Pixels per streamed frame: 720p's 921,600. Larger frames break the H.264 level most phone
     * hardware encoders negotiate (3.1), and the encoder then stalls after a few seconds.
     */
    const val PIXELS = 921_600
    private val VIDEO_CODECS = setOf("VP8", "VP9", "H264", "AV1", "H265")

    /** Stream width for a view of this size: about [PIXELS] pixels, never above the view itself. */
    fun streamWidth(viewW: Int, viewH: Int): Int {
        if (viewW <= 0 || viewH <= 0) return 640
        val w = kotlin.math.sqrt(PIXELS.toDouble() * viewW / viewH).toInt()
        return w.coerceAtMost(viewW).coerceAtLeast(320)
    }

    /** Adds start/min/max bitrates to every video codec and a bandwidth line to the video section. */
    fun munge(sdp: String): String {
        val nl = if (sdp.contains("\r\n")) "\r\n" else "\n"
        val lines = sdp.split(nl).let { if (it.lastOrNull() == "") it.dropLast(1) else it }
        val params = "x-google-start-bitrate=$START_KBPS;x-google-min-bitrate=$MIN_KBPS;x-google-max-bitrate=$MAX_KBPS"
        // Payload types of real video codecs (not rtx/red/fec).
        val videoPts = HashSet<String>()
        var inVideo = false
        for (l in lines) {
            if (l.startsWith("m=")) inVideo = l.startsWith("m=video")
            if (inVideo && l.startsWith("a=rtpmap:")) {
                val pt = l.substringAfter("a=rtpmap:").substringBefore(' ')
                val codec = l.substringAfter(' ').substringBefore('/').uppercase()
                if (codec in VIDEO_CODECS) videoPts += pt
            }
        }
        val withFmtp = lines.filter { it.startsWith("a=fmtp:") }.map { it.substringAfter("a=fmtp:").substringBefore(' ') }.toSet()
        val out = ArrayList<String>(lines.size + 8)
        inVideo = false
        var hasBandwidth = false
        for (l in lines) {
            if (l.startsWith("m=")) { inVideo = l.startsWith("m=video"); hasBandwidth = false }
            when {
                inVideo && l.startsWith("b=") -> { if (!hasBandwidth) out += "b=AS:$MAX_KBPS"; hasBandwidth = true }
                inVideo && l.startsWith("c=") -> { out += l; if (!hasBandwidth) { out += "b=AS:$MAX_KBPS"; hasBandwidth = true } }
                inVideo && l.startsWith("a=fmtp:") && l.substringAfter("a=fmtp:").substringBefore(' ') in videoPts -> {
                    val head = l.substringBefore(' ')
                    val kept = l.substringAfter(' ', "").split(';').map { it.trim() }
                        .filter { it.isNotEmpty() && !(it.startsWith("x-google-") && it.contains("bitrate")) }
                    out += "$head " + (kept + params).joinToString(";")
                }
                inVideo && l.startsWith("a=rtpmap:") -> {
                    out += l
                    val pt = l.substringAfter("a=rtpmap:").substringBefore(' ')
                    if (pt in videoPts && pt !in withFmtp) out += "a=fmtp:$pt $params"
                }
                else -> out += l
            }
        }
        return out.joinToString(nl) + nl
    }
}
