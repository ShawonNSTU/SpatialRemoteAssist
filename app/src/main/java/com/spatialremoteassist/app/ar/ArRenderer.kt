package com.spatialremoteassist.app.ar

import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import com.google.ar.core.Anchor
import com.google.ar.core.Plane
import com.google.ar.core.Point
import com.google.ar.core.Pose
import com.google.ar.core.Session
import com.google.ar.core.TrackingFailureReason
import com.google.ar.core.TrackingState
import com.spatialremoteassist.core.ar.ArMath
import com.spatialremoteassist.core.ar.CameraPose
import com.spatialremoteassist.core.ar.RobotPath
import com.spatialremoteassist.core.ar.Sketching
import com.spatialremoteassist.core.session.SessionMessage
import com.spatialremoteassist.core.session.Sketch
import com.spatialremoteassist.core.session.SketchKind
import com.spatialremoteassist.core.ar.ScreenPoint
import com.spatialremoteassist.core.guide.RobotOrientation
import com.spatialremoteassist.core.model.RobotPart
import com.spatialremoteassist.core.model.Vec3
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.ConcurrentLinkedQueue
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

enum class TrackingUi { INITIALIZING, FIND_FLOOR, READY_TO_PLACE, PLACED, LOST }

/** What the Compose overlay needs from the last rendered frame, in surface pixels. */
data class OverlayFrame(
    val tracking: TrackingUi = TrackingUi.INITIALIZING,
    val hint: String? = null,
    val parts: Map<RobotPart, ScreenPoint> = emptyMap(),
    /** Parts on the face that is down; their points sit on the visible face right above them. */
    val hidden: Set<RobotPart> = emptySet(),
    val marks: Map<String, ScreenPoint> = emptyMap(),
    val centre: ScreenPoint? = null,
    val flipping: Boolean = false,
    /** Just above the robot, for the floating status tag. */
    val hud: ScreenPoint? = null,
)

/**
 * Renders the camera feed and the robot for the AR diagnosis screen.
 *
 * With the virtual robot, a 3D model of the robot is drawn on the floor where the owner
 * taps. With a real robot, the owner taps the robot itself and only a tracking ring is
 * drawn; part labels are then projected onto the physical robot.
 */
class ArRenderer(
    private val session: Session,
    private val drawVirtualRobot: Boolean,
    private val displayRotation: () -> Int,
) : GLSurfaceView.Renderer {

    private val background = BackgroundRenderer()
    private val meshProgram = MeshProgram()
    private var robotMeshes: List<Mesh> = emptyList()
    private var shadowMesh: Mesh? = null
    private var ring: Mesh? = null
    private val taps = ConcurrentLinkedQueue<Pair<Float, Float>>()
    private var anchor: Anchor? = null
    private var width = 1
    private var height = 1
    private var flipAngle = 0f
    private var lastFrameNs = 0L

    @Volatile var targetOrientation: RobotOrientation = RobotOrientation.UPRIGHT
    @Volatile var faultParts: Set<RobotPart> = emptySet()
    @Volatile var warnParts: Set<RobotPart> = emptySet()
    @Volatile var marks: Map<String, Vec3> = emptyMap()
    @Volatile private var resetRequested = false

    // ---- expert drawings pinned in the room ----
    /** Drawings to show, in the anchor frame (from the session). */
    @Volatile var sketches: List<Sketch> = emptyList()
    /** Called on the GL thread with a drawing the phone pinned in the room. */
    @Volatile var onSketch: ((Sketch) -> Unit)? = null
    private val sketchRequests = ConcurrentLinkedQueue<SessionMessage.SketchRequest>()
    private var sketchMeshesFor: List<Sketch>? = null
    private var sketchMeshes: List<Pair<Sketch, List<Mesh>>> = emptyList()
    private var pin: Mesh? = null
    /** Camera poses of recent video frames, so a drawing uses the view the expert actually saw. */
    private val poses = object : LinkedHashMap<Long, CameraPose>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, CameraPose>?) = size > 45
    }
    @Volatile var latestFrameId = 0L
        private set
    private var lastView: FloatArray? = null
    private var lastProjection: FloatArray? = null

    // ---- planned path and driving after a restart ----
    /** Show the robot's route on the floor; red when something blocks it. */
    @Volatile var showPath: Boolean = true
    @Volatile var pathBlocked: Boolean = false
    /** True once the robot is cleaning again: the 3D robot drives its route. */
    @Volatile var driving: Boolean = false
    @Volatile private var driveResetRequested = false
    private var driveDistance = 0f
    private var pathMesh: Mesh? = null
    private var pathGlow: Mesh? = null

    fun requestSketch(r: SessionMessage.SketchRequest) { sketchRequests.add(r) }

    @Volatile private var snapshotRequest: Pair<java.io.File, () -> Unit>? = null
    private val snapshotCapture = FrameCapture(targetWidth = 720, intervalMs = 0)

    /** Saves the next rendered frame (camera, robot and drawings) as a PNG, then calls [done]. */
    fun requestSnapshot(file: java.io.File, done: () -> Unit) { snapshotRequest = file to done }
    fun resetDrive() { driveResetRequested = true }

    /** Receives the rendered view for the expert's live video, about 15 times a second. */
    @Volatile var frameSink: com.spatialremoteassist.app.call.ArFrameSink? = null
    /** Called on the GL thread when an expert's tap on the video lands on the robot. */
    @Volatile var onMark: ((Vec3, String) -> Unit)? = null
    private val markRequests = ConcurrentLinkedQueue<Triple<Float, Float, String>>()
    private val capture = FrameCapture()

    private val _overlay = MutableStateFlow(OverlayFrame())
    val overlay: StateFlow<OverlayFrame> = _overlay.asStateFlow()

    fun onTap(x: Float, y: Float) { taps.add(x to y) }

    /** The expert tapped the live video at (u, v), 0..1 from the top-left. */
    fun requestMark(u: Float, v: Float, label: String) { markRequests.add(Triple(u, v, label)) }
    fun reset() { resetRequested = true }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        GLES20.glClearColor(0f, 0f, 0f, 1f)
        background.create()
        meshProgram.create()
        robotMeshes = RobotGeometry.powerbot()
        shadowMesh = RobotGeometry.shadow()
        ring = RobotGeometry.floorRing(0.19f, 0.205f, floatArrayOf(0.37f, 0.88f, 0.83f))
        pin = RobotGeometry.pinCone()
        val lifted = RobotPath.points.map { it.copy(y = 0.003f) }
        pathMesh = RobotGeometry.ribbon(lifted, 0.035f, dash = 0.06f)
        pathGlow = RobotGeometry.ribbon(lifted, 0.09f)
        sketchMeshesFor = null
        session.setCameraTextureName(background.textureId)
    }

    override fun onSurfaceChanged(gl: GL10?, w: Int, h: Int) {
        width = w; height = h
        GLES20.glViewport(0, 0, w, h)
        session.setDisplayGeometry(displayRotation(), w, h)
    }

    override fun onDrawFrame(gl: GL10?) {
        drawScene()
        snapshotRequest?.let { (file, done) ->
            snapshotRequest = null
            val captured = snapshotCapture.maybeCapture(width, height) { rgba, w, h, _ ->
                val bitmap = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888)
                bitmap.copyPixelsFromBuffer(rgba)
                Thread {
                    runCatching { file.outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) } }
                    bitmap.recycle()
                    done()
                }.start()
            }
            if (!captured) done()
        }
        frameSink?.let { sink ->
            if (capture.maybeCapture(width, height, sink)) {
                val v = lastView; val p = lastProjection
                latestFrameId++
                if (v != null && p != null) poses[latestFrameId] = CameraPose(v, p)
            }
        }
    }

    private fun drawScene() {
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT)
        val frame = runCatching { session.update() }.getOrNull() ?: return
        background.draw(frame)
        val camera = frame.camera

        if (resetRequested) {
            anchor?.detach(); anchor = null; resetRequested = false; taps.clear(); driveDistance = 0f
        }

        if (camera.trackingState != TrackingState.TRACKING) {
            taps.clear()
            val hint = when (camera.trackingFailureReason) {
                TrackingFailureReason.INSUFFICIENT_LIGHT -> "Too dark. Turn on a light."
                TrackingFailureReason.EXCESSIVE_MOTION -> "Move the phone more slowly."
                TrackingFailureReason.INSUFFICIENT_FEATURES -> "Point at a textured floor area."
                else -> null
            }
            _overlay.value = OverlayFrame(if (anchor == null) TrackingUi.INITIALIZING else TrackingUi.LOST, hint)
            return
        }

        val floorFound = session.getAllTrackables(Plane::class.java).any {
            it.trackingState == TrackingState.TRACKING && it.type == Plane.Type.HORIZONTAL_UPWARD_FACING
        }

        taps.poll()?.let { (x, y) -> if (anchor == null) placeAnchor(frame, x, y) }

        val view = FloatArray(16).also { camera.getViewMatrix(it, 0) }
        val projection = FloatArray(16).also { camera.getProjectionMatrix(it, 0, 0.05f, 30f) }
        lastView = view; lastProjection = projection
        val a = anchor?.takeIf { it.trackingState == TrackingState.TRACKING }
        if (a == null) {
            _overlay.value = OverlayFrame(if (floorFound) TrackingUi.READY_TO_PLACE else TrackingUi.FIND_FLOOR)
            return
        }

        // Animate turning the robot over.
        val now = System.nanoTime()
        val dt = if (lastFrameNs == 0L) 0f else (now - lastFrameNs) / 1e9f
        lastFrameNs = now
        val target = if (targetOrientation == RobotOrientation.FLIPPED) PI.toFloat() else 0f
        val step = PI.toFloat() * dt / 0.9f
        flipAngle = if (abs(target - flipAngle) <= step) target else flipAngle + step * Math.signum(target - flipAngle)
        val flipping = flipAngle != target

        val home = FloatArray(16).also { a.pose.toMatrix(it, 0) }
        // Drive along the route once the robot is cleaning again.
        if (driveResetRequested) { driveDistance = 0f; driveResetRequested = false }
        if (driving && drawVirtualRobot) driveDistance = min(RobotPath.length, driveDistance + 0.22f * dt)
        val drivePose = RobotPath.poseAt(driveDistance)
        val anchorMatrix = ArMath.multiply(home, ArMath.multiply(ArMath.translation(Vec3(drivePose.x, 0f, drivePose.z)), ArMath.rotationY(drivePose.yaw)))
        val h = ArMath.ROBOT_HEIGHT_M
        val model = ArMath.multiply(
            anchorMatrix,
            ArMath.multiply(ArMath.translation(Vec3(0f, h / 2, 0f)), ArMath.multiply(ArMath.rotationZ(flipAngle), ArMath.translation(Vec3(0f, -h / 2, 0f)))),
        )
        val viewProjection = FloatArray(16).also { Matrix.multiplyMM(it, 0, projection, 0, view, 0) }
        val mvp = FloatArray(16).also { Matrix.multiplyMM(it, 0, viewProjection, 0, model, 0) }

        val homeMvp = FloatArray(16).also { Matrix.multiplyMM(it, 0, viewProjection, 0, home, 0) }
        val seconds = now / 1e9f
        if (showPath && drawVirtualRobot) drawPath(homeMvp, home, seconds)

        if (drawVirtualRobot) {
            // Match the room's brightness so the model doesn't glow in a dim room.
            val estimate = frame.lightEstimate
            val light = if (estimate.state == com.google.ar.core.LightEstimate.State.VALID)
                (estimate.pixelIntensity * 1.9f).coerceIn(0.35f, 1.25f) else 1f
            val eye = floatArrayOf(camera.pose.tx(), camera.pose.ty(), camera.pose.tz())

            shadowMesh?.let { sm ->
                val shadowMvp = FloatArray(16).also { Matrix.multiplyMM(it, 0, viewProjection, 0, anchorMatrix, 0) }
                GLES20.glEnable(GLES20.GL_BLEND)
                GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)
                GLES20.glDepthMask(false)
                meshProgram.draw(sm, shadowMvp, anchorMatrix, sm.color, 1f, shadow = true)
                GLES20.glDepthMask(true)
                GLES20.glDisable(GLES20.GL_BLEND)
            }

            val pulse = 0.5f + 0.5f * sin(now / 1e9f * 2f * PI.toFloat() * 1.2f)
            for (mesh in robotMeshes) {
                val color = when (mesh.part) {
                    in faultParts -> mix(floatArrayOf(1f, 0.42f, 0.37f), floatArrayOf(1f, 0.75f, 0.7f), pulse)
                    in warnParts -> mix(mesh.color, floatArrayOf(1f, 0.77f, 0.42f), 0.6f)
                    else -> mesh.color
                }
                meshProgram.draw(mesh, mvp, model, color, 1f, eye, light)
            }
        } else {
            ring?.let { r ->
                val ringMvp = FloatArray(16).also { Matrix.multiplyMM(it, 0, viewProjection, 0, anchorMatrix, 0) }
                GLES20.glEnable(GLES20.GL_BLEND)
                GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)
                meshProgram.draw(r, ringMvp, anchorMatrix, r.color, 0.8f)
                GLES20.glDisable(GLES20.GL_BLEND)
            }
        }

        drawSketches(homeMvp, viewProjection, home, seconds)

        val orientation = targetOrientation
        while (true) {
            val r = sketchRequests.poll() ?: break
            if (flipping) continue
            // The expert saw the video a moment ago: use the camera pose from then.
            val pose = poses[r.frameId - 1] ?: poses[r.frameId] ?: CameraPose(view, projection)
            Sketching.resolve(r.kind, r.points, pose, home, orientation)?.let { pts ->
                onSketch?.invoke(Sketch(r.id, "", r.kind, pts, r.colorArgb))
            }
        }
        while (true) {
            val (u, v, label) = markRequests.poll() ?: break
            if (flipping) continue
            ArMath.screenToRobot(u, v, view, projection, anchorMatrix, orientation)?.let { p -> onMark?.invoke(p, label) }
        }
        val hidden = RobotPart.entries.filterNot { faceVisible(it, orientation) }.toSet()
        val parts = if (flipping) emptyMap() else RobotPart.entries.associateWith { part ->
            val local = if (part in hidden) part.local.copy(y = if (orientation == RobotOrientation.UPRIGHT) h else 0f) else part.local
            ArMath.project(ArMath.robotToWorld(anchorMatrix, local, orientation), view, projection, width, height)
        }
        val markPoints = if (flipping) emptyMap() else marks.mapValues { (_, p) ->
            ArMath.project(ArMath.robotToWorld(anchorMatrix, p, orientation), view, projection, width, height)
        }
        val centre = ArMath.project(ArMath.robotToWorld(anchorMatrix, Vec3(0f, h, 0f), RobotOrientation.UPRIGHT), view, projection, width, height)
        val hud = ArMath.project(ArMath.robotToWorld(anchorMatrix, Vec3(0f, 0.34f, 0f), RobotOrientation.UPRIGHT), view, projection, width, height)
        _overlay.value = OverlayFrame(TrackingUi.PLACED, null, parts, hidden, markPoints, centre, flipping, hud)
    }

    private fun blend(on: Boolean) {
        if (on) {
            GLES20.glEnable(GLES20.GL_BLEND)
            GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)
            GLES20.glDepthMask(false)
        } else {
            GLES20.glDepthMask(true)
            GLES20.glDisable(GLES20.GL_BLEND)
        }
    }

    private fun drawPath(mvp: FloatArray, model: FloatArray, seconds: Float) {
        val core = pathMesh ?: return
        val glow = pathGlow ?: return
        val color = when {
            pathBlocked -> floatArrayOf(1f, 0.36f, 0.32f)
            driving -> floatArrayOf(0.37f, 0.88f, 0.83f)
            else -> floatArrayOf(0.85f, 0.9f, 0.95f)
        }
        val pulse = 0.5f + 0.5f * sin(seconds * 4f)
        blend(true)
        meshProgram.draw(glow, mvp, model, color, if (pathBlocked) 0.12f + 0.12f * pulse else 0.12f, flat = true)
        meshProgram.draw(core, mvp, model, color, 0.85f, flat = true)
        blend(false)
    }

    private fun drawSketches(mvp: FloatArray, viewProjection: FloatArray, home: FloatArray, seconds: Float) {
        val current = sketches
        if (current !== sketchMeshesFor) {
            sketchMeshes = current.map { sk ->
                sk to when (sk.kind) {
                    SketchKind.ARROW -> listOf(
                        RobotGeometry.ribbon(sk.points, 0.05f), RobotGeometry.ribbon(sk.points, 0.018f),
                        RobotGeometry.arrowHead(sk.points.first(), sk.points.last(), 0.09f),
                    )
                    else -> listOf(RobotGeometry.ribbon(sk.points, 0.05f), RobotGeometry.ribbon(sk.points, 0.018f))
                }
            }
            sketchMeshesFor = current
        }
        if (sketchMeshes.isEmpty()) return
        val pulse = 0.5f + 0.5f * sin(seconds * 3f)
        blend(true)
        for ((sk, meshes) in sketchMeshes) {
            val c = argb(sk.colorArgb)
            meshProgram.draw(meshes[0], mvp, home, c, 0.22f + 0.18f * pulse, flat = true)
            meshProgram.draw(meshes[1], mvp, home, c, 1f, flat = true)
            if (meshes.size > 2) meshProgram.draw(meshes[2], mvp, home, c, 1f, flat = true)
        }
        blend(false)
        // A bobbing "look here" marker above every circle.
        val cone = pin ?: return
        for ((sk, _) in sketchMeshes) {
            if (sk.kind != SketchKind.CIRCLE || sk.points.isEmpty()) continue
            val cx = sk.points.map { it.x }.average().toFloat()
            val cz = sk.points.map { it.z }.average().toFloat()
            val y = sk.points.first().y + 0.16f + 0.035f * sin(seconds * 3.2f)
            val model = ArMath.multiply(home, ArMath.multiply(ArMath.translation(Vec3(cx, y, cz)), ArMath.rotationY(seconds * 1.5f)))
            val m = FloatArray(16).also { Matrix.multiplyMM(it, 0, viewProjection, 0, model, 0) }
            meshProgram.draw(cone, m, model, argb(sk.colorArgb), 1f, light = 1.1f)
        }
    }

    private fun argb(c: Long) = floatArrayOf(((c shr 16) and 0xFF) / 255f, ((c shr 8) and 0xFF) / 255f, (c and 0xFF) / 255f)

    /** Parts on the bottom face are hidden while the robot is upright, and the top ones once it is turned over. */
    private fun faceVisible(part: RobotPart, o: RobotOrientation): Boolean = when (part.side) {
        com.spatialremoteassist.core.model.PartSide.TOP -> o == RobotOrientation.UPRIGHT
        com.spatialremoteassist.core.model.PartSide.BOTTOM -> o == RobotOrientation.FLIPPED
        com.spatialremoteassist.core.model.PartSide.FRONT -> true
    }

    private fun placeAnchor(frame: com.google.ar.core.Frame, x: Float, y: Float) {
        val hit = frame.hitTest(x, y).firstOrNull { h ->
            when (val t = h.trackable) {
                is Plane -> t.type == Plane.Type.HORIZONTAL_UPWARD_FACING && t.isPoseInPolygon(h.hitPose)
                is Point -> t.orientationMode == Point.OrientationMode.ESTIMATED_SURFACE_NORMAL
                else -> false
            }
        } ?: return
        // Face the robot's front bumper towards the camera so part labels line up with a real robot.
        val p = hit.hitPose
        val cam = frame.camera.pose
        val yaw = atan2(cam.tx() - p.tx(), cam.tz() - p.tz())
        val pose = Pose(floatArrayOf(p.tx(), p.ty(), p.tz()), floatArrayOf(0f, sin(yaw / 2), 0f, cos(yaw / 2)))
        anchor = session.createAnchor(pose)
    }

    private fun mix(a: FloatArray, b: FloatArray, t: Float) = FloatArray(3) { a[it] + (b[it] - a[it]) * min(1f, t) }
}

/**
 * Copies what was just drawn into a small top-down RGBA image for the video call:
 * a GPU blit (which also flips it right way up) into a 480-pixel-wide buffer, then a read.
 */
private class FrameCapture(private val targetWidth: Int = 480, private val intervalMs: Long = 66) {
    private var fbo = 0
    private var rbo = 0
    private var w = 0
    private var h = 0
    private var buffer: java.nio.ByteBuffer? = null
    private var lastNs = 0L

    /** Returns true when a frame was sent. */
    fun maybeCapture(surfaceW: Int, surfaceH: Int, sink: com.spatialremoteassist.app.call.ArFrameSink): Boolean {
        val now = System.nanoTime()
        if (now - lastNs < intervalMs * 1_000_000) return false
        lastNs = now
        if (surfaceW <= 1 || surfaceH <= 1) return false
        val tw = targetWidth
        // Multiples of 16 keep hardware video encoders happy.
        val th = ((surfaceH.toFloat() / surfaceW * tw).toInt() / 16) * 16
        if (tw != w || th != h || fbo == 0) allocate(tw, th)
        val buf = buffer ?: return false
        android.opengl.GLES30.glBindFramebuffer(android.opengl.GLES30.GL_READ_FRAMEBUFFER, 0)
        android.opengl.GLES30.glBindFramebuffer(android.opengl.GLES30.GL_DRAW_FRAMEBUFFER, fbo)
        android.opengl.GLES30.glBlitFramebuffer(
            0, 0, surfaceW, surfaceH, 0, h, w, 0,
            GLES20.GL_COLOR_BUFFER_BIT, GLES20.GL_LINEAR,
        )
        android.opengl.GLES30.glBindFramebuffer(android.opengl.GLES30.GL_READ_FRAMEBUFFER, fbo)
        buf.clear()
        GLES20.glReadPixels(0, 0, w, h, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, buf)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        buf.position(0)
        sink.onFrame(buf, w, h, now)
        return true
    }

    private fun allocate(tw: Int, th: Int) {
        if (fbo != 0) {
            GLES20.glDeleteFramebuffers(1, intArrayOf(fbo), 0)
            GLES20.glDeleteRenderbuffers(1, intArrayOf(rbo), 0)
        }
        val ids = IntArray(1)
        GLES20.glGenFramebuffers(1, ids, 0); fbo = ids[0]
        GLES20.glGenRenderbuffers(1, ids, 0); rbo = ids[0]
        GLES20.glBindRenderbuffer(GLES20.GL_RENDERBUFFER, rbo)
        GLES20.glRenderbufferStorage(GLES20.GL_RENDERBUFFER, android.opengl.GLES30.GL_RGBA8, tw, th)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo)
        GLES20.glFramebufferRenderbuffer(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_RENDERBUFFER, rbo)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        w = tw; h = th
        buffer = java.nio.ByteBuffer.allocateDirect(tw * th * 4).order(java.nio.ByteOrder.nativeOrder())
    }
}
