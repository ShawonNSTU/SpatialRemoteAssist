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
    private val depth = DepthOcclusion()
    /** True when the phone measures depth, so real objects hide the robot and drawings behind them. */
    val depthActive: Boolean get() = depth.available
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
        depth.create()
        meshProgram.depth = depth
        session.setCameraTextureName(background.textureId)
    }

    override fun onSurfaceChanged(gl: GL10?, w: Int, h: Int) {
        width = w; height = h
        GLES20.glViewport(0, 0, w, h)
        depth.viewport(w, h)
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
        val now = System.nanoTime()
        val dt = if (lastFrameNs == 0L) 0f else (now - lastFrameNs) / 1e9f
        lastFrameNs = now
        val seconds = now / 1e9f
        val viewProjection = FloatArray(16).also { Matrix.multiplyMM(it, 0, projection, 0, view, 0) }
        depth.update(frame, session)

        // Expert drawings are pinned to the real room, robot placed or not.
        val a = anchor?.takeIf { it.trackingState == TrackingState.TRACKING }
        while (true) {
            val r = sketchRequests.poll() ?: break
            // The expert saw the video a moment ago: use the camera pose from then.
            val pose = poses[r.frameId - 1] ?: poses[r.frameId] ?: CameraPose(view, projection)
            val homePose = a?.let { FloatArray(16).also { m -> it.pose.toMatrix(m, 0) } }
            // A drawing that can't be placed is reported, never allowed to stop the AR view.
            runCatching { pinSketch(frame, r, pose, homePose) }.onFailure {
                android.util.Log.e("ArRenderer", "Couldn't pin drawing", it)
                onSketchMissed?.invoke()
            }
        }

        if (a == null) {
            drawSketches(viewProjection, view, seconds)
            _overlay.value = OverlayFrame(if (floorFound) TrackingUi.READY_TO_PLACE else TrackingUi.FIND_FLOOR)
            return
        }

        // Animate turning the robot over.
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
        val mvp = FloatArray(16).also { Matrix.multiplyMM(it, 0, viewProjection, 0, model, 0) }

        val homeMvp = FloatArray(16).also { Matrix.multiplyMM(it, 0, viewProjection, 0, home, 0) }
        if (showPath && drawVirtualRobot) drawPath(homeMvp, home, seconds, view)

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
                meshProgram.draw(sm, shadowMvp, anchorMatrix, sm.color, 1f, shadow = true, view = view)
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
                meshProgram.draw(mesh, mvp, model, color, 1f, eye, light, view = view)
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

        drawSketches(viewProjection, view, seconds)

        val orientation = targetOrientation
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

    private fun drawPath(mvp: FloatArray, model: FloatArray, seconds: Float, view: FloatArray) {
        val core = pathMesh ?: return
        val glow = pathGlow ?: return
        val color = when {
            pathBlocked -> floatArrayOf(1f, 0.36f, 0.32f)
            driving -> floatArrayOf(0.37f, 0.88f, 0.83f)
            else -> floatArrayOf(0.85f, 0.9f, 0.95f)
        }
        val pulse = 0.5f + 0.5f * sin(seconds * 4f)
        blend(true)
        meshProgram.draw(glow, mvp, model, color, if (pathBlocked) 0.12f + 0.12f * pulse else 0.12f, flat = true, view = view)
        meshProgram.draw(core, mvp, model, color, 0.85f, flat = true, view = view)
        blend(false)
    }

    // ---- drawings pinned to the real room ----

    private class Pinned(val anchor: Anchor, val createdNs: Long)
    private val pinned = HashMap<String, Pinned>()
    private val sketchMeshCache = HashMap<String, List<Mesh>>()

    /**
     * Pins one expert drawing in the room. The first point (circle centre, arrow tail) is cast
     * from the camera pose the expert saw into ARCore's view of the real scene: planes (floor,
     * table, wall), depth points (any object, when the phone supports depth) or feature points.
     * An ARCore anchor is created there with +Y along the surface normal, and the rest of the
     * drawing is built in that anchor's frame, so it lies flat on that surface and ARCore keeps
     * it in place. If nothing is hit, the floor under the robot is used when the robot is placed.
     */
    private fun pinSketch(frame: com.google.ar.core.Frame, r: SessionMessage.SketchRequest, pose: CameraPose, home: FloatArray?) {
        val rays = r.points.mapNotNull { Sketching.worldRay(it, pose) }
        if (rays.size != r.points.size || rays.isEmpty()) return
        fun hit(ray: Pair<Vec3, Vec3>): com.google.ar.core.HitResult? {
            val (o, d) = ray
            return runCatching { frame.hitTest(floatArrayOf(o.x, o.y, o.z), 0, floatArrayOf(d.x, d.y, d.z), 0) }.getOrNull()
                ?.firstOrNull { h ->
                    when (val t = h.trackable) {
                        is Plane -> t.isPoseInPolygon(h.hitPose) && t.trackingState == TrackingState.TRACKING
                        is com.google.ar.core.DepthPoint -> true
                        is Point -> t.orientationMode == Point.OrientationMode.ESTIMATED_SURFACE_NORMAL
                        else -> false
                    }
                }
        }
        val first = hit(rays[0])
        val (o0, d0) = rays[0]
        val anchor: Anchor
        val surface: String
        when {
            // 1. A recognised surface: floor, table, wall, or an object (depth).
            first != null -> {
                anchor = first.createAnchor()
                surface = describe(first, frame.camera.pose.ty())
            }
            else -> {
                // 2. Any tracked point there (glossy or dark surfaces give few), facing the camera.
                val loose = runCatching { frame.hitTest(floatArrayOf(o0.x, o0.y, o0.z), 0, floatArrayOf(d0.x, d0.y, d0.z), 0) }
                    .getOrNull()?.firstOrNull { it.trackable is Point }
                // 3. The floor, extended beyond the part ARCore has mapped so far.
                val floorY = session.getAllTrackables(Plane::class.java)
                    .filter { it.trackingState == TrackingState.TRACKING && it.type == Plane.Type.HORIZONTAL_UPWARD_FACING }
                    .minByOrNull { it.centerPose.ty() }?.centerPose?.ty()
                    ?: home?.let { it[13] }
                val onFloor = floorY?.let { Sketching.hitHorizontal(o0, d0, it) }
                when {
                    loose != null -> {
                        val p = loose.hitPose
                        anchor = session.createAnchor(Pose(floatArrayOf(p.tx(), p.ty(), p.tz()), Sketching.quatFromUp(d0 * -1f)))
                        surface = "the robot or an object"
                    }
                    onFloor != null -> {
                        anchor = session.createAnchor(Pose.makeTranslation(onFloor.x, onFloor.y, onFloor.z))
                        surface = "the floor"
                    }
                    else -> {
                        // 4. Estimated position along the line of sight (about where the robot is).
                        val dist = home?.let { Vec3(it[12], it[13], it[14]) }?.let { (it - o0).length() }?.coerceIn(0.4f, 3f) ?: 1.2f
                        val (spot, q) = Sketching.estimatedSpot(o0, d0, dist)
                        anchor = session.createAnchor(Pose(floatArrayOf(spot.x, spot.y, spot.z), q))
                        surface = "an estimated spot"
                    }
                }
            }
        }
        val anchorMatrix = FloatArray(16).also { anchor.pose.toMatrix(it, 0) }
        val worldHits = HashMap<Int, Vec3>()
        if (r.kind != SketchKind.CIRCLE) {
            for (i in 1 until rays.size) hit(rays[i])?.hitPose?.let { hp -> worldHits[i] = Vec3(hp.tx(), hp.ty(), hp.tz()) }
        }
        val points = Sketching.onSurface(r.kind, rays, anchorMatrix) { i -> worldHits[i] }
        if (points == null) { anchor.detach(); onSketchMissed?.invoke(); return }
        pinned[r.id] = Pinned(anchor, System.nanoTime())
        onSketch?.invoke(Sketch(r.id, "", r.kind, points, r.colorArgb, surface))
    }

    private fun describe(h: com.google.ar.core.HitResult, cameraY: Float): String = when (val t = h.trackable) {
        is Plane -> when (t.type) {
            Plane.Type.VERTICAL -> "a wall"
            Plane.Type.HORIZONTAL_DOWNWARD_FACING -> "a ceiling"
            else -> if (cameraY - h.hitPose.ty() > 0.9f) "the floor" else "a table or shelf"
        }
        else -> "an object"
    }

    /** Called when an expert drawing landed on nothing the phone could recognise. */
    @Volatile var onSketchMissed: (() -> Unit)? = null

    private fun drawSketches(viewProjection: FloatArray, view: FloatArray, seconds: Float) {
        val current = sketches
        val ids = current.map { it.id }.toSet()
        // Forget drawings that were undone or cleared (but not ones still on their way into the session).
        val nowNs = System.nanoTime()
        pinned.entries.removeAll { (id, p) ->
            val gone = id !in ids && nowNs - p.createdNs > 3_000_000_000L
            if (gone) { p.anchor.detach(); sketchMeshCache.remove(id) }
            gone
        }
        if (current.isEmpty()) return
        val pulse = 0.5f + 0.5f * sin(seconds * 3f)
        val visible = current.mapNotNull { sk ->
            val p = pinned[sk.id] ?: return@mapNotNull null
            if (p.anchor.trackingState != TrackingState.TRACKING) return@mapNotNull null
            val model = FloatArray(16).also { p.anchor.pose.toMatrix(it, 0) }
            val meshes = sketchMeshCache.getOrPut(sk.id) {
                when (sk.kind) {
                    SketchKind.ARROW -> listOf(
                        RobotGeometry.ribbon(sk.points, 0.05f), RobotGeometry.ribbon(sk.points, 0.018f),
                        RobotGeometry.arrowHead(sk.points.first(), sk.points.last(), 0.09f),
                    )
                    else -> listOf(RobotGeometry.ribbon(sk.points, 0.05f), RobotGeometry.ribbon(sk.points, 0.018f))
                }
            }
            Triple(sk, model, meshes)
        }
        blend(true)
        for ((sk, model, meshes) in visible) {
            val mvp = FloatArray(16).also { Matrix.multiplyMM(it, 0, viewProjection, 0, model, 0) }
            val c = argb(sk.colorArgb)
            meshProgram.draw(meshes[0], mvp, model, c, 0.22f + 0.18f * pulse, flat = true, view = view)
            meshProgram.draw(meshes[1], mvp, model, c, 1f, flat = true, view = view)
            if (meshes.size > 2) meshProgram.draw(meshes[2], mvp, model, c, 1f, flat = true, view = view)
        }
        blend(false)
        // A bobbing "look here" marker standing off every circle, along the surface normal.
        val cone = pin ?: return
        for ((sk, anchorModel, _) in visible) {
            if (sk.kind != SketchKind.CIRCLE) continue
            val y = 0.16f + 0.035f * sin(seconds * 3.2f)
            val model = ArMath.multiply(anchorModel, ArMath.multiply(ArMath.translation(Vec3(0f, y, 0f)), ArMath.rotationY(seconds * 1.5f)))
            val m = FloatArray(16).also { Matrix.multiplyMM(it, 0, viewProjection, 0, model, 0) }
            meshProgram.draw(cone, m, model, argb(sk.colorArgb), 1f, light = 1.1f, view = view)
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
