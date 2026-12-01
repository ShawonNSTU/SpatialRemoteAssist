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

    private val _overlay = MutableStateFlow(OverlayFrame())
    val overlay: StateFlow<OverlayFrame> = _overlay.asStateFlow()

    fun onTap(x: Float, y: Float) { taps.add(x to y) }
    fun reset() { resetRequested = true }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        GLES20.glClearColor(0f, 0f, 0f, 1f)
        background.create()
        meshProgram.create()
        robotMeshes = RobotGeometry.virtualRobot()
        ring = RobotGeometry.floorRing(0.175f, 0.19f, floatArrayOf(0.37f, 0.88f, 0.83f))
        session.setCameraTextureName(background.textureId)
    }

    override fun onSurfaceChanged(gl: GL10?, w: Int, h: Int) {
        width = w; height = h
        GLES20.glViewport(0, 0, w, h)
        session.setDisplayGeometry(displayRotation(), w, h)
    }

    override fun onDrawFrame(gl: GL10?) {
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT)
        val frame = runCatching { session.update() }.getOrNull() ?: return
        background.draw(frame)
        val camera = frame.camera

        if (resetRequested) {
            anchor?.detach(); anchor = null; resetRequested = false; taps.clear()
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

        val anchorMatrix = FloatArray(16).also { a.pose.toMatrix(it, 0) }
        val h = ArMath.ROBOT_HEIGHT_M
        val model = ArMath.multiply(
            anchorMatrix,
            ArMath.multiply(ArMath.translation(Vec3(0f, h / 2, 0f)), ArMath.multiply(ArMath.rotationZ(flipAngle), ArMath.translation(Vec3(0f, -h / 2, 0f)))),
        )
        val viewProjection = FloatArray(16).also { Matrix.multiplyMM(it, 0, projection, 0, view, 0) }
        val mvp = FloatArray(16).also { Matrix.multiplyMM(it, 0, viewProjection, 0, model, 0) }

        if (drawVirtualRobot) {
            val pulse = 0.5f + 0.5f * sin(now / 1e9f * 2f * PI.toFloat() * 1.2f)
            for (mesh in robotMeshes) {
                val color = when (mesh.part) {
                    in faultParts -> mix(floatArrayOf(1f, 0.42f, 0.37f), floatArrayOf(1f, 0.75f, 0.7f), pulse)
                    in warnParts -> floatArrayOf(1f, 0.77f, 0.42f)
                    else -> mesh.color
                }
                meshProgram.draw(mesh, mvp, model, color, 1f)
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

        val orientation = targetOrientation
        val hidden = RobotPart.entries.filterNot { faceVisible(it, orientation) }.toSet()
        val parts = if (flipping) emptyMap() else RobotPart.entries.associateWith { part ->
            val local = if (part in hidden) part.local.copy(y = if (orientation == RobotOrientation.UPRIGHT) h else 0f) else part.local
            ArMath.project(ArMath.robotToWorld(anchorMatrix, local, orientation), view, projection, width, height)
        }
        val markPoints = if (flipping) emptyMap() else marks.mapValues { (_, p) ->
            ArMath.project(ArMath.robotToWorld(anchorMatrix, p, orientation), view, projection, width, height)
        }
        val centre = ArMath.project(ArMath.robotToWorld(anchorMatrix, Vec3(0f, h, 0f), RobotOrientation.UPRIGHT), view, projection, width, height)
        _overlay.value = OverlayFrame(TrackingUi.PLACED, null, parts, hidden, markPoints, centre, flipping)
    }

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
