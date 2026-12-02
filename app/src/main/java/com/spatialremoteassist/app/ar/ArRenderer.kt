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
import com.spatialremoteassist.core.ar.RobotAlignment
import com.spatialremoteassist.core.ar.AnchorStabilizer
import com.spatialremoteassist.core.ar.RobotPlacement
import com.spatialremoteassist.core.ar.RobotFinder
import com.spatialremoteassist.core.ar.RobotLock
import com.spatialremoteassist.core.ar.RobotSpec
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

/** The movement the AR is showing: where (on screen), which way, what, and how far along. */
data class GuideCue(
    val at: ScreenPoint,
    val to: ScreenPoint,
    val kind: com.spatialremoteassist.core.guide.MotionKind,
    val label: String,
    val progress: Float,
    val index: Int,
    val count: Int,
    val inHand: Boolean,
)

/** Name of the printed robot marker in the AR image database. */
const val MARKER_NAME = "robot"

enum class TrackingUi { INITIALIZING, FIND_FLOOR, READY_TO_PLACE, SEARCHING, PLACED, LOST }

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
    /** One line of what the AR is seeing, for troubleshooting from a screenshot. */
    val debug: String? = null,
    /** Where the 3D step demonstrator stands on screen (for its label). */
    val demo: ScreenPoint? = null,
    /** The movement being shown right now, at its exact point on screen. */
    val guide: GuideCue? = null,
    /** While searching: 1 = scanning the floor, 2 = scanning the robot. */
    val scanStep: Int = 0,
    val floorProgress: Float = 0f,
    val robotProgress: Float = 0f,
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
    virtualModel: Boolean,
    private val displayRotation: () -> Int,
) : GLSurfaceView.Renderer {

    /**
     * True: draw the 3D POWERbot (no robot in the room). False (real robot): draw only an outline that
     * the technician aligns to the real robot, plus highlights on its parts.
     */
    @Volatile var drawVirtualRobot: Boolean = virtualModel

    // ---- aligning the AR frame to a real robot ----
    /** True while the technician is fitting the outline to the real robot (drag / twist), false once locked. */
    @Volatile var aligning: Boolean = false
        private set
    private val adjustments = ConcurrentLinkedQueue<Triple<Float, Float, Float>>()
    /** Drag by (dx, dy) pixels and rotate by [degrees] on screen. */
    fun adjust(dx: Float, dy: Float, degrees: Float) { if (aligning) adjustments.add(Triple(dx, dy, degrees)) }
    fun lockAlignment() {
        aligning = false; lockRequested = true
        // First time with this robot: learn its lid now, while it's fitted and in view.
        if (!drawVirtualRobot && store?.hasImage != true) learnRequested = 30
    }

    // ---- learning the robot's lid, then recognising it by image matching ----

    /** Where the learned lid photo is kept (set by the screen). */
    @Volatile var store: RobotTopStore? = null
    /** Frames left to try learning (the camera image is sometimes not ready). */
    @Volatile private var learnRequested = 0
    /** Waiting to see the learned lid once, to measure how the front relates to the photo. */
    private var calibrating = false
    private var markerYawOffset = 0f
    private var noteUntilNs = 0L
    private var note: String? = null
    val robotLearned: Boolean get() = store?.let { it.hasImage && it.yawOffset != null } == true

    private fun showNote(text: String, seconds: Int = 4) { note = text; noteUntilNs = System.nanoTime() + seconds * 1_000_000_000L }

    /** Crops the robot's lid out of the camera image and adds it to ARCore's image tracking. */
    private fun learnRobotTop(frame: com.google.ar.core.Frame) {
        if (learnRequested <= 0) return
        val st = store ?: run { learnRequested = 0; return }
        val a = anchor ?: run { learnRequested = 0; return }
        val v = lastView ?: return
        val p = lastProjection ?: return
        learnRequested--
        val home = smoothHome ?: homeTarget(a)
        val centre = Vec3(home[12], home[13] + spec.topHeightM, home[14])
        // The rim, on screen, then in camera-image pixels.
        val viewPts = FloatArray(32)
        for (i in 0 until 16) {
            val t = (2 * PI * i / 16).toFloat()
            val sp = ArMath.project(centre + Vec3(cos(t) * spec.radiusM, 0f, sin(t) * spec.radiusM), v, p, width, height)
            if (!sp.visible) {
                if (learnRequested == 0) showNote("To learn the robot, keep all of it in view and press Lock again", 6)
                return
            }
            viewPts[2 * i] = sp.x; viewPts[2 * i + 1] = sp.y
        }
        val imgPts = FloatArray(32)
        frame.transformCoordinates2d(com.google.ar.core.Coordinates2d.VIEW, viewPts, com.google.ar.core.Coordinates2d.IMAGE_PIXELS, imgPts)
        val image = try { frame.acquireCameraImage() } catch (e: Exception) { return }
        image.use { img ->
            var x0 = Float.MAX_VALUE; var y0 = Float.MAX_VALUE; var x1 = -Float.MAX_VALUE; var y1 = -Float.MAX_VALUE
            for (i in 0 until 16) { x0 = min(x0, imgPts[2 * i]); x1 = maxOf(x1, imgPts[2 * i]); y0 = min(y0, imgPts[2 * i + 1]); y1 = maxOf(y1, imgPts[2 * i + 1]) }
            val l = x0.toInt().coerceIn(0, img.width - 1); val t = y0.toInt().coerceIn(0, img.height - 1)
            val r = x1.toInt().coerceIn(l + 1, img.width); val b = y1.toInt().coerceIn(t + 1, img.height)
            val w = r - l; val h = b - t
            if (w < 80 || h < 80) { learnRequested = 0; showNote("Move a little closer to the robot and press Lock again", 6); return }
            val plane = img.planes[0]
            val buf = plane.buffer
            val px = IntArray(w * h)
            for (yy in 0 until h) for (xx in 0 until w) {
                val y = buf.get((t + yy) * plane.rowStride + (l + xx) * plane.pixelStride).toInt() and 0xFF
                px[yy * w + xx] = (0xFF shl 24) or (y shl 16) or (y shl 8) or y
            }
            var bmp = android.graphics.Bitmap.createBitmap(px, w, h, android.graphics.Bitmap.Config.ARGB_8888)
            // ARCore wants at least 300 px.
            if (minOf(w, h) < 320) {
                val k = 320f / minOf(w, h)
                bmp = android.graphics.Bitmap.createScaledBitmap(bmp, (w * k).toInt(), (h * k).toInt(), true)
            }
            st.widthM = spec.radiusM * 2 * (w.toFloat() / maxOf(w, h))
            st.save(bmp)
        }
        learnRequested = 0
        val db = st.buildDatabase(session)
        if (db == null || !st.hasImage) { showNote("The lid has too little detail to learn here. Try with more light.", 6); return }
        runCatching {
            val cfg = session.config
            cfg.augmentedImageDatabase = db
            session.configure(cfg)
        }.onFailure { showNote("Couldn't learn the robot this time", 4); return }
        calibrating = true
        showNote("Learning the robot… hold still")
    }
    @Volatile private var lockRequested = false
    private var smoothHome: FloatArray? = null

    /**
     * The anchor's pose, low-pass filtered: ARCore refines anchors as it learns the room, and
     * those small corrections otherwise show up as the overlay shaking. Big jumps (re-placing,
     * dragging) are taken at once.
     */
    private fun smoothedHome(a: Anchor): FloatArray {
        val target = homeTarget(a)
        val prev = smoothHome
        if (prev == null || aligning) { smoothHome = target; return target }
        val dx = target[12] - prev[12]; val dy = target[13] - prev[13]; val dz = target[14] - prev[14]
        val dist = kotlin.math.sqrt(dx * dx + dy * dy + dz * dz)
        val rot = kotlin.math.abs(target[0] - prev[0]) + kotlin.math.abs(target[2] - prev[2])
        if (dist > 0.12f || rot > 0.3f) { smoothHome = target; return target }
        val k = 0.18f
        val out = FloatArray(16) { i -> prev[i] + (target[i] - prev[i]) * k }
        // Keep the rotation part orthonormal (only yaw is used, so re-normalise the X and Z axes).
        fun norm(i: Int) { val l = kotlin.math.sqrt(out[i] * out[i] + out[i + 1] * out[i + 1] + out[i + 2] * out[i + 2]).coerceAtLeast(1e-6f); out[i] /= l; out[i + 1] /= l; out[i + 2] /= l }
        norm(0); norm(4); norm(8)
        smoothHome = out
        return out
    }

    /** Re-attaches the robot's anchor to the floor plane under it, which ARCore keeps steadier. */
    private fun attachToFloor(frame: com.google.ar.core.Frame) {
        if (!lockRequested) return
        lockRequested = false
        val a = anchor ?: return
        val pose = a.pose
        val plane = session.getAllTrackables(Plane::class.java).firstOrNull {
            it.trackingState == TrackingState.TRACKING && it.subsumedBy == null &&
                it.type == Plane.Type.HORIZONTAL_UPWARD_FACING &&
                kotlin.math.abs(it.centerPose.ty() - pose.ty()) < 0.08f &&
                it.isPoseInPolygon(Pose.makeTranslation(pose.tx(), it.centerPose.ty(), pose.tz()))
        } ?: return
        val next = runCatching { plane.createAnchor(pose) }.getOrNull() ?: return
        a.detach()
        anchor = next
    }
    fun startAligning() { if (anchor != null) aligning = true }

    // ---- printed marker on the robot's lid: exact position and front in about a second ----

    /** True while the robot's frame comes from the marker (ARCore keeps that anchor on the image). */
    @Volatile var lockedByMarker = false
        private set
    /** The technician moved the fit by hand after a marker lock: keep theirs. */
    @Volatile private var markerOverride = false
    private var markerFloorY: Float? = null

    /** Robot frame (floor centre, +Z = front) for the current anchor. */
    private fun homeTarget(a: Anchor): FloatArray {
        // Every placement is a world anchor at the robot's floor centre, turned to its front.
        return FloatArray(16).also { a.pose.toMatrix(it, 0) }
    }

    private fun checkMarker(frame: com.google.ar.core.Frame) {
        if (drawVirtualRobot) return
        val images = frame.getUpdatedTrackables(com.google.ar.core.AugmentedImage::class.java).filter {
            it.trackingState == TrackingState.TRACKING &&
                it.trackingMethod == com.google.ar.core.AugmentedImage.TrackingMethod.FULL_TRACKING
        }
        val learned = images.firstOrNull { it.name == LEARNED_NAME }
        if (learned != null && calibrating) {
            // Just learned: compare the recognised lid with the fit the technician made.
            calibrating = false
            val a = anchor
            if (a != null) {
                val home = smoothHome ?: homeTarget(a)
                val f = learned.centerPose.rotateVector(floatArrayOf(0f, 0f, -1f))
                val imageYaw = atan2(f[0], f[2])
                val userYaw = atan2(home[8], home[10])
                val off = kotlin.math.hypot(learned.centerPose.tx() - home[12], learned.centerPose.tz() - home[14])
                if (off < 0.1f) {
                    store?.saveYawOffset(userYaw - imageYaw)
                    showNote("Robot learned · next time it's recognised automatically", 5)
                } else {
                    store?.clear()
                    showNote("Couldn't learn the robot: refit it and press Lock again", 6)
                }
            }
            return
        }
        if (markerOverride || calibrating || aligning) return
        val offset = store?.yawOffset
        val image = images.firstOrNull { it.name == MARKER_NAME }
            ?: learned?.takeIf { offset != null }
            ?: return
        markerYawOffset = if (image.name == LEARNED_NAME) offset ?: 0f else 0f
        val camY = frame.camera.pose.ty()
        // Floor from a detected plane or the depth map, else the lid's known height.
        val floor = floorHeight(camY) ?: finderFloorY
        // The image says where the lid is; the robot's floor centre is below it, turned to its front.
        val c = image.centerPose
        if (floor != null && kotlin.math.abs(c.ty() - floor - spec.topHeightM) < 0.06f) markerFloorY = floor
        val f = c.rotateVector(floatArrayOf(0f, 0f, -1f))
        val estimate = RobotPlacement(c.tx(), markerFloorY ?: (c.ty() - spec.topHeightM), c.tz(), atan2(f[0], f[2]) + markerYawOffset)
        // Each frame's estimate jitters: the placement only moves for a real, consistent change.
        val settled = imageStab.offer(estimate) ?: return
        placeAt(settled)
        lockedByMarker = true
        aligning = false
        placedAutomatically = true
        frontDetected = true
        placeLock.reset(); depthStab.reset()
    }

    /** Hand fitting after an image lock: from now on the technician's fit wins. */
    private fun detachFromMarker() {
        lockedByMarker = false
        markerOverride = true
    }

    private val imageStab = AnchorStabilizer(moveM = 0.025f, turnRad = 0.07f, needed = 8, firstNeeded = 4)
    private val depthStab = AnchorStabilizer(moveM = 0.06f, turnRad = 0.3f, needed = 6, firstNeeded = 1)

    // ---- Record for support: ~20 s of camera, depth and pose, for replay away from the device ----

    private class RecordRequest(val file: java.io.File, val seconds: Int, val onDone: (java.io.File?) -> Unit)
    @Volatile private var recordRequest: RecordRequest? = null
    private var recorder: com.spatialremoteassist.core.replay.SupportRecording.Writer? = null
    private var recording: RecordRequest? = null
    private var recordEndNs = 0L
    private var recordStartNs = 0L
    private var recordFrameNo = 0L
    private var recordIndex = 0
    private val recordThread = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "support-record").apply { isDaemon = true } }
    /** Seconds left while recording, 0 otherwise (for the screen). */
    val recordingLeft = kotlinx.coroutines.flow.MutableStateFlow(0)

    fun startRecording(file: java.io.File, seconds: Int = 20, onDone: (java.io.File?) -> Unit) {
        recordRequest = RecordRequest(file, seconds, onDone)
    }

    private fun recordFrame(frame: com.google.ar.core.Frame) {
        val now = System.nanoTime()
        recordRequest?.let { req ->
            recordRequest = null
            if (recorder == null) {
                recorder = runCatching {
                    com.spatialremoteassist.core.replay.SupportRecording.Writer(
                        java.io.FileOutputStream(req.file),
                        com.spatialremoteassist.core.replay.SupportRecording.Header(
                            "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}", "BSG XR Assist", spec.model,
                            if (lockedByMarker) "placed by image" else if (anchor != null) "placed" else "searching",
                        ),
                    )
                }.getOrNull()
                if (recorder == null) { android.os.Handler(android.os.Looper.getMainLooper()).post { req.onDone(null) }; return }
                recording = req; recordStartNs = now; recordEndNs = now + req.seconds * 1_000_000_000L; recordIndex = 0
            }
        }
        val w = recorder ?: return
        val req = recording ?: return
        recordingLeft.value = ((recordEndNs - now) / 1_000_000_000L + 1).toInt().coerceAtLeast(0)
        if (now >= recordEndNs) {
            recorder = null; recording = null; recordingLeft.value = 0
            recordThread.execute {
                val ok = runCatching { w.close() }.isSuccess && w.frames > 0
                android.os.Handler(android.os.Looper.getMainLooper()).post { req.onDone(if (ok) req.file else null) }
            }
            return
        }
        if (recordFrameNo++ % 6L != 0L) return // about 5 frames a second
        val cam = frame.camera
        val intr = cam.imageIntrinsics
        val pose = FloatArray(16).also { cam.pose.toMatrix(it, 0) }
        val image = try { frame.acquireCameraImage() } catch (e: Exception) { return }
        val (nv21, iw, ih) = image.use { img -> Triple(toNv21(img), img.width, img.height) }
        var dw = 0; var dh = 0
        val depth = runCatching {
            frame.acquireDepthImage16Bits().use { d ->
                dw = d.width; dh = d.height
                val pl = d.planes[0]; val buf = pl.buffer.order(java.nio.ByteOrder.nativeOrder())
                ShortArray(dw * dh) { k -> buf.getShort((k / dw) * pl.rowStride + (k % dw) * pl.pixelStride) }
            }
        }.getOrNull()
        val a = anchor
        val meta = com.spatialremoteassist.core.replay.SupportRecording.FrameMeta(
            recordIndex++, (now - recordStartNs) / 1_000_000, pose.toList(),
            intr.focalLength[0], intr.focalLength[1], intr.principalPoint[0], intr.principalPoint[1],
            intr.imageDimensions[0], intr.imageDimensions[1], if (depth != null) dw else 0, if (depth != null) dh else 0,
            floorHeight(cam.pose.ty()) ?: finderFloorY,
            a?.pose?.let { listOf(it.tx(), it.ty(), it.tz(), robotYaw) },
        )
        recordThread.execute {
            runCatching {
                val jpeg = java.io.ByteArrayOutputStream().also {
                    android.graphics.YuvImage(nv21, android.graphics.ImageFormat.NV21, iw, ih, null)
                        .compressToJpeg(android.graphics.Rect(0, 0, iw, ih), 80, it)
                }.toByteArray()
                w.frame(meta, jpeg, depth)
            }
        }
    }

    /** Camera image (YUV_420_888) to NV21 bytes, whatever the plane strides. */
    private fun toNv21(img: android.media.Image): ByteArray {
        val w = img.width; val h = img.height
        val out = ByteArray(w * h * 3 / 2)
        val y = img.planes[0]; val u = img.planes[1]; val v = img.planes[2]
        val yb = y.buffer
        for (row in 0 until h) for (col in 0 until w) out[row * w + col] = yb.get(row * y.rowStride + col * y.pixelStride)
        var k = w * h
        val ub = u.buffer; val vb = v.buffer
        for (row in 0 until h / 2) for (col in 0 until w / 2) {
            out[k++] = vb.get(row * v.rowStride + col * v.pixelStride)
            out[k++] = ub.get(row * u.rowStride + col * u.pixelStride)
        }
        return out
    }

    /** Puts the robot's world anchor at [p] (floor centre, turned to its front). */
    private fun placeAt(p: RobotPlacement) {
        val next = runCatching { session.createAnchor(Pose(floatArrayOf(p.x, p.y, p.z), RobotAlignment.yawQuat(p.yaw))) }.getOrNull() ?: return
        anchor?.detach()
        anchor = next
        robotYaw = p.yaw
    }

    // ---- finding the real robot by itself (depth + the model's known shape) ----

    /** The robot model, from the device profile: size, top height and where its turret is. */
    @Volatile var spec: RobotSpec = RobotSpec.POWERBOT
    private val depthEnabled by lazy { runCatching { session.config.depthMode != com.google.ar.core.Config.DepthMode.DISABLED }.getOrDefault(false) }
    /** True when this phone can find the robot by itself; otherwise the technician taps it. */
    val canAutoFind: Boolean get() = depthEnabled && !drawVirtualRobot
    private val finderThread = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "robot-finder").apply { isDaemon = true } }
    private val finderBusy = java.util.concurrent.atomic.AtomicBoolean(false)
    private class FinderOut(val detection: RobotFinder.Detection?)
    private val finderOut = java.util.concurrent.atomic.AtomicReference<FinderOut?>(null)
    private val placeLock = RobotLock(needed = 3, agreeM = 0.05f)
    private val healLock = RobotLock(needed = 4, agreeM = 0.04f)
    private var finderFrame = 0L
    @Volatile private var finderFloorY: Float? = null
    @Volatile private var lastPointCount = 0
    @Volatile private var lastMiss: String? = null
    private var searchStartNs = 0L
    /** The technician moved the fit by hand: don't second-guess position (or turn) from then on. */
    @Volatile private var manualMove = false
    @Volatile private var manualTurn = false
    /** How the robot was placed, for the on-screen status. */
    @Volatile var placedAutomatically = false
        private set
    @Volatile var frontDetected = false
        private set

    private fun runFinder(frame: com.google.ar.core.Frame) {
        finderOut.getAndSet(null)?.let { onDetection(frame, it.detection) }
        finderFrame++
        val wanted = anchor == null || (!aligning && !manualMove && !driving && targetOrientation == RobotOrientation.UPRIGHT)
        // About 6 looks a second while searching, 2 a second once placed (just to correct drift).
        val every = if (anchor == null) 5L else 15L
        if (!wanted || finderFrame % every != 0L || !finderBusy.compareAndSet(false, true)) return
        val cam = frame.camera.pose
        val points = runCatching { depthPoints(frame) }.getOrNull()
        lastPointCount = points?.size ?: 0
        if (points != null && anchor == null) runCatching { updateCloud(points, cam.ty()) }
        if (points == null || points.size < 200) { lastMiss = "no depth yet"; finderBusy.set(false); return }
        val known = floorHeight(cam.ty())
        val robotSpec = spec
        val camPos = Vec3(cam.tx(), cam.ty(), cam.tz())
        // Once placed, only look around the current fit.
        val near = anchor?.pose?.let { Vec3(it.tx(), it.ty(), it.tz()) }
        finderThread.execute {
            val r = runCatching { RobotFinder.search(points, camPos.y, robotSpec, known, near = near, camera = camPos) }.getOrNull()
            lastMiss = r?.miss?.name?.lowercase()?.replace('_', ' ') ?: if (r?.detection != null) "robot seen" else "error"
            r?.floorY?.let { finderFloorY = it }
            finderOut.set(FinderOut(r?.detection))
            finderBusy.set(false)
        }
    }

    private fun onDetection(frame: com.google.ar.core.Frame, d: RobotFinder.Detection?) {
        if (d != null) finderFloorY = d.floorY
        val a = anchor
        if (a == null) {
            val settled = placeLock.offer(d) ?: return
            val cam = frame.camera.pose
            frontDetected = settled.yaw != null
            robotYaw = settled.yaw ?: RobotAlignment.yawToward(settled.centre, Vec3(cam.tx(), cam.ty(), cam.tz()))
            anchor = session.createAnchor(Pose(floatArrayOf(settled.centre.x, settled.centre.y, settled.centre.z), RobotAlignment.yawQuat(robotYaw)))
            placedAutomatically = true
            // Front seen: done. Front not seen (turret hidden): ask for one twist.
            aligning = !frontDetected
            lockRequested = frontDetected
            placeLock.reset(); healLock.reset()
            return
        }
        // Placed: only a real, consistent drift (6+ agreeing looks, 6 cm or more) moves it.
        // Image locks are more precise than depth, and a hand fit is the technician's call.
        if (d == null || aligning || manualMove || driving || lockedByMarker) return
        val p = a.pose
        if (depthStab.placement == null) depthStab.set(RobotPlacement(p.tx(), p.ty(), p.tz(), robotYaw))
        val est = RobotPlacement(d.centre.x, d.floorY, d.centre.z, if (manualTurn) robotYaw else d.yaw ?: robotYaw)
        val moved = depthStab.offer(est) ?: return
        if (kotlin.math.hypot(moved.x - p.tx(), moved.z - p.tz()) > 0.5f) return
        placeAt(moved)
        lockRequested = true
    }

    /**
     * The depth map as world points, a few thousand of them. The depth image lines up with the
     * camera image, so the camera image's lens values (scaled) turn pixels into rays.
     */
    private fun depthPoints(frame: com.google.ar.core.Frame): List<Vec3>? {
        val image = try { frame.acquireDepthImage16Bits() } catch (e: Exception) { return null }
        image.use { img ->
            val w = img.width; val h = img.height
            val plane = img.planes[0]
            val buf = plane.buffer.order(java.nio.ByteOrder.nativeOrder())
            val row = plane.rowStride; val px = plane.pixelStride
            val intr = frame.camera.imageIntrinsics
            val dims = intr.imageDimensions
            val f = intr.focalLength; val c = intr.principalPoint
            val sx = w.toFloat() / dims[0]; val sy = h.toFloat() / dims[1]
            val fx = f[0] * sx; val fy = f[1] * sy; val cx = c[0] * sx; val cy = c[1] * sy
            val pose = frame.camera.pose
            val step = maxOf(1, w / 128)
            val out = ArrayList<Vec3>((w / step) * (h / step))
            val local = FloatArray(3)
            var v = 0
            while (v < h) {
                var u = 0
                while (u < w) {
                    val mm = buf.getShort(v * row + u * px).toInt() and 0xFFFF
                    if (mm in 150..3000) {
                        val z = mm / 1000f
                        local[0] = (u - cx) / fx * z
                        local[1] = -(v - cy) / fy * z
                        local[2] = -z
                        val wp = pose.transformPoint(local)
                        out += Vec3(wp[0], wp[1], wp[2])
                    }
                    u += step
                }
                v += step
            }
            return out
        }
    }

    private fun diagnostics(cameraY: Float): String {
        val floor = floorHeight(cameraY) ?: finderFloorY
        val parts = listOf(
            if (robotLearned) "robot learned" else "robot not learned",
            if (depthEnabled) "depth ${lastPointCount} pts" else "no depth on this device",
            if (floor != null) "floor %.2f m below".format(cameraY - floor) else "no floor yet",
            lastMiss ?: "",
        ).filter { it.isNotEmpty() }
        return parts.joinToString(" · ")
    }

    /** While searching: a ring settling onto the robot as detections agree. */
    private fun drawCandidate(viewProjection: FloatArray, view: FloatArray, seconds: Float) {
        val c = placeLock.candidate ?: return
        val ring = topRing ?: return
        val model = ArMath.multiply(
            ArMath.translation(Vec3(c.centre.x, c.floorY + spec.topHeightM + 0.003f, c.centre.z)),
            ArMath.rotationY(c.yaw ?: robotYaw),
        )
        val m = FloatArray(16).also { Matrix.multiplyMM(it, 0, viewProjection, 0, model, 0) }
        val pulse = 0.5f + 0.5f * sin(seconds * 6f)
        blend(true)
        meshProgram.draw(ring, m, model, floatArrayOf(0.37f, 0.88f, 0.83f), 0.3f + 0.5f * placeLock.progress * (0.6f + 0.4f * pulse), flat = true, view = view)
        blend(false)
    }
    private var robotYaw = 0f
    private var topRing: Mesh? = null
    private val pointProgram = PointProgram()

    // ---- scanning visuals: the floor as a dot grid, the robot as a sweeping point cloud ----
    private var floorDots: java.nio.FloatBuffer? = null
    private var floorDotCount = 0
    private var floorArea = 0f
    private var cloudDots: java.nio.FloatBuffer? = null
    private var cloudCount = 0
    private var scanFrame = 0L

    private fun updateFloorDots(cameraY: Float) {
        if (scanFrame++ % 15L != 0L) return
        val out = ArrayList<Float>()
        var area = 0f
        for (plane in session.getAllTrackables(Plane::class.java)) {
            if (plane.trackingState != TrackingState.TRACKING || plane.subsumedBy != null) continue
            if (plane.type != Plane.Type.HORIZONTAL_UPWARD_FACING || plane.centerPose.ty() > cameraY - 0.3f) continue
            area += plane.extentX * plane.extentZ
            val poly = plane.polygon
            val n = poly.limit() / 2
            if (n < 3) continue
            val xs = FloatArray(n) { poly.get(2 * it) }; val zs = FloatArray(n) { poly.get(2 * it + 1) }
            val step = 0.07f
            var x = xs.min()
            while (x <= xs.max()) {
                var z = zs.min()
                while (z <= zs.max()) {
                    if (insidePolygon(x, z, xs, zs) && out.size < 3 * 2500) {
                        val w = plane.centerPose.transformPoint(floatArrayOf(x, 0f, z))
                        out += w[0]; out += w[1] + 0.002f; out += w[2]
                    }
                    z += step
                }
                x += step
            }
        }
        floorArea = area
        floorDots = floatBuffer(out.toFloatArray())
        floorDotCount = out.size / 3
    }

    private fun insidePolygon(x: Float, z: Float, xs: FloatArray, zs: FloatArray): Boolean {
        var inside = false
        var j = xs.size - 1
        for (i in xs.indices) {
            if ((zs[i] > z) != (zs[j] > z) && x < (xs[j] - xs[i]) * (z - zs[i]) / (zs[j] - zs[i]) + xs[i]) inside = !inside
            j = i
        }
        return inside
    }

    /** Depth points standing up from the floor (the robot, the dock, ...), to show what's scanned. */
    private fun updateCloud(points: List<Vec3>, cameraY: Float) {
        val floor = floorHeight(cameraY) ?: finderFloorY ?: return
        val raised = points.filter { val h = it.y - floor; h in 0.02f..0.3f }
        val stride = maxOf(1, raised.size / 3000)
        val arr = FloatArray((raised.size / stride) * 3)
        var k = 0
        for (i in raised.indices step stride) {
            if (k + 3 > arr.size) break
            val p = raised[i]; arr[k++] = p.x; arr[k++] = p.y; arr[k++] = p.z
        }
        cloudDots = floatBuffer(arr)
        cloudCount = k / 3
    }

    private fun drawScan(viewProjection: FloatArray, seconds: Float) {
        GLES20.glEnable(GLES20.GL_BLEND)
        GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)
        GLES20.glDepthMask(false)
        val size = width / 90f
        floorDots?.let { pointProgram.draw(it, floorDotCount, viewProjection, floatArrayOf(0.85f, 0.95f, 1f), 0.55f, size, seconds, sweep = false) }
        if (!drawVirtualRobot) cloudDots?.let { pointProgram.draw(it, cloudCount, viewProjection, floatArrayOf(0.37f, 0.88f, 0.83f), 0.95f, size * 1.5f, seconds, sweep = true) }
        GLES20.glDepthMask(true)
        GLES20.glDisable(GLES20.GL_BLEND)
    }
    private var footRing: Mesh? = null
    private var frontArrow: Mesh? = null
    private var highlightRing: Mesh? = null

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

    /** The current guided-fix step, acted out by the 3D demonstrator beside the robot. */
    @Volatile var demoCue: com.spatialremoteassist.core.guide.ArCue? = null
    @Volatile var demoPart: RobotPart? = null
    /** Which side of the robot the demonstrator stands on (+1 right, -1 left; 0 = not chosen). */
    private var demoSide = 0f
    private var demoScreen: ScreenPoint? = null

    // ---- step-by-step guidance: the current repair step acted out in AR ----

    /** The current repair step (null when no guidance runs). Set by the screen. */
    @Volatile var guideStep: com.spatialremoteassist.core.guide.RepairStep? = null
    @Volatile var guideStepNumber = 0
    @Volatile var guideStepCount = 0
    private var shownStep: com.spatialremoteassist.core.guide.RepairStep? = null
    private var stepStartNs = 0L
    private var guideCue: GuideCue? = null

    private val motionSeconds = 2.4f

    /** Which motion of the step is playing and how far (0..1, eased), from the step's start. */
    private fun motionNow(step: com.spatialremoteassist.core.guide.RepairStep): Pair<Int, Float> {
        val n = step.motions.size.coerceAtLeast(1)
        val t = (System.nanoTime() - stepStartNs) / 1e9f
        val cycle = t % (motionSeconds * n)
        val i = (cycle / motionSeconds).toInt().coerceIn(0, n - 1)
        val local = (cycle - i * motionSeconds) / motionSeconds
        // Move for 70% of the slot, then hold so the end position can be seen.
        val p = (local / 0.7f).coerceIn(0f, 1f)
        return i to p * p * (3 - 2 * p)
    }

    private fun xf(m: FloatArray, v: Vec3) = Vec3(
        m[0] * v.x + m[4] * v.y + m[8] * v.z + m[12],
        m[1] * v.x + m[5] * v.y + m[9] * v.z + m[13],
        m[2] * v.x + m[6] * v.y + m[10] * v.z + m[14],
    )

    private fun xfDir(m: FloatArray, v: Vec3) = Vec3(
        m[0] * v.x + m[4] * v.y + m[8] * v.z,
        m[1] * v.x + m[5] * v.y + m[9] * v.z,
        m[2] * v.x + m[6] * v.y + m[10] * v.z,
    )

    /** Rotation turning the arrow mesh (which points down, -Y) to point along [d]. */
    private fun pointAlong(d: Vec3): FloatArray {
        val len = kotlin.math.sqrt(d.x * d.x + d.y * d.y + d.z * d.z).coerceAtLeast(1e-6f)
        val nx = d.x / len; val ny = d.y / len; val nz = d.z / len
        val r = FloatArray(16).also { Matrix.setIdentityM(it, 0) }
        // axis = (-Y) x n = (-nz, 0, nx); angle = acos(-ny)
        val ax = -nz; val az = nx
        val axisLen = kotlin.math.sqrt(ax * ax + az * az)
        if (axisLen < 1e-4f) {
            if (ny > 0f) Matrix.setRotateM(r, 0, 180f, 1f, 0f, 0f)
            return r
        }
        val angle = Math.toDegrees(kotlin.math.acos((-ny).coerceIn(-1f, 1f).toDouble())).toFloat()
        Matrix.setRotateM(r, 0, angle, ax / axisLen, 0f, az / axisLen)
        return r
    }

    private fun drawArrow(viewProjection: FloatArray, at: Vec3, dir: Vec3, color: FloatArray, alpha: Float, view: FloatArray) {
        val mesh = pin ?: return
        val m = ArMath.multiply(ArMath.translation(at), pointAlong(dir))
        val mvp = FloatArray(16).also { Matrix.multiplyMM(it, 0, viewProjection, 0, m, 0) }
        meshProgram.draw(mesh, mvp, m, color, alpha, flat = true, view = view)
    }

    private fun drawRipple(viewProjection: FloatArray, at: Vec3, model: FloatArray, scale: Float, color: FloatArray, alpha: Float, view: FloatArray) {
        val ring = highlightRing ?: return
        val rot = model.copyOf().also { it[12] = 0f; it[13] = 0f; it[14] = 0f }
        val m = ArMath.multiply(ArMath.translation(at), rot).also { Matrix.scaleM(it, 0, scale, scale, scale) }
        val mvp = FloatArray(16).also { Matrix.multiplyMM(it, 0, viewProjection, 0, m, 0) }
        meshProgram.draw(ring, mvp, m, color, alpha, flat = true, view = view)
    }

    /** Where the moving part is, relative to its place, for a motion at progress [e]. */
    private fun partOffset(m: com.spatialremoteassist.core.guide.ArMotion, e: Float): Vec3 {
        val d = m.dir; val t = m.travelM
        return when (m.kind) {
            com.spatialremoteassist.core.guide.MotionKind.LIFT_OUT, com.spatialremoteassist.core.guide.MotionKind.DETACH,
            com.spatialremoteassist.core.guide.MotionKind.OPEN_LID, com.spatialremoteassist.core.guide.MotionKind.PICK_UP -> d * (t * e)
            // Comes in from the opposite side and lands in place.
            com.spatialremoteassist.core.guide.MotionKind.CLICK_IN, com.spatialremoteassist.core.guide.MotionKind.PUSH_IN -> d * (-t * (1 - e))
            else -> Vec3(0f, 0f, 0f)
        }
    }

    /**
     * The step on the real robot, at the exact points: a see-through copy of the part moving the
     * way the hands should move it (the real part stays visible), an arrow along the movement, a
     * ripple where to press or where it clicks; the arc for turning the robot over. Steps done
     * with a part in the hands play on the 3D model beside the robot instead.
     */
    /** The 3D guidance layer, when this device runs it (the animated hand and parts come from there). */
    @Volatile var guidance: GuidanceLayer? = null
    private val filamentGuides: Boolean get() = guidance?.ready == true

    /** Frame of the 3D model beside the robot: 45 cm to the side facing the technician, 80% size. */
    private fun demoMatrix(anchorMatrix: FloatArray, eye: FloatArray): FloatArray {
        if (demoSide == 0f) {
            val inv = ArMath.invert(anchorMatrix)
            if (inv != null) {
                val camLocalX = inv[0] * eye[0] + inv[4] * eye[1] + inv[8] * eye[2] + inv[12]
                demoSide = if (camLocalX >= 0f) 1f else -1f
            }
        }
        val side = if (demoSide == 0f) 1f else demoSide
        return ArMath.multiply(anchorMatrix, ArMath.translation(Vec3(side * 0.45f, 0f, 0.02f))).also { Matrix.scaleM(it, 0, 0.8f, 0.8f, 0.8f) }
    }

    private fun drawGuide(viewProjection: FloatArray, model: FloatArray, eye: FloatArray, view: FloatArray) {
        val step = guideStep
        if (step == null || step.motions.isEmpty() || anchor == null) { guideCue = null; shownStep = null; return }
        if (filamentGuides) {
            // The 3D layer animates the step; keep only the pinned step label here.
            if (step !== shownStep) { shownStep = step; stepStartNs = System.nanoTime() }
            val (i, _) = motionNow(step)
            val motion = step.motions[i]
            val v = lastView; val pr = lastProjection
            guideCue = if (v != null && pr != null) GuideCue(ArMath.project(xf(model, motion.at), v, pr, width, height), ArMath.project(xf(model, motion.at), v, pr, width, height), motion.kind, motion.label, 0f, i, step.motions.size, step.inHand) else null
            return
        }
        if (step !== shownStep) { shownStep = step; stepStartNs = System.nanoTime() }
        val (i, e) = motionNow(step)
        val motion = step.motions[i]
        val seconds = (System.nanoTime() - stepStartNs) / 1e9f
        val red = floatArrayOf(1f, 0.36f, 0.32f)
        val teal = floatArrayOf(0.37f, 0.88f, 0.83f)
        val amber = floatArrayOf(1f, 0.77f, 0.42f)
        val at = xf(model, motion.at)
        val dirW = xfDir(model, motion.dir)
        GLES20.glEnable(GLES20.GL_BLEND)
        GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)
        GLES20.glDepthMask(false)
        if (!step.inHand) {
            when (motion.kind) {
                com.spatialremoteassist.core.guide.MotionKind.PRESS, com.spatialremoteassist.core.guide.MotionKind.SWITCH -> {
                    // The press lands at 60% of the movement: ripples spread from there.
                    val r = ((e - 0.55f) / 0.45f).coerceIn(0f, 1f)
                    drawRipple(viewProjection, at, model, 0.35f + r * 1.2f, amber, (1f - r) * 0.95f, view)
                    drawRipple(viewProjection, at, model, 0.3f, amber, 0.9f, view)
                }
                com.spatialremoteassist.core.guide.MotionKind.LIFT_OUT, com.spatialremoteassist.core.guide.MotionKind.DETACH,
                com.spatialremoteassist.core.guide.MotionKind.OPEN_LID, com.spatialremoteassist.core.guide.MotionKind.CLICK_IN,
                com.spatialremoteassist.core.guide.MotionKind.PUSH_IN -> {
                    val offset = partOffset(motion, e)
                    val ghost = ArMath.multiply(model, ArMath.translation(offset))
                    val mvp = FloatArray(16).also { Matrix.multiplyMM(it, 0, viewProjection, 0, ghost, 0) }
                    for (mesh in robotMeshes) if (mesh.part == step.part) meshProgram.draw(mesh, mvp, ghost, red, 0.55f, eye = eye, hologram = true, time = seconds)
                    val tip = xf(model, motion.at + offset + motion.dir * 0.035f)
                    drawArrow(viewProjection, tip, dirW, red, 0.95f, view)
                    if (motion.kind == com.spatialremoteassist.core.guide.MotionKind.CLICK_IN && e > 0.95f) {
                        drawRipple(viewProjection, at, model, 1.4f, teal, 0.8f, view)
                    }
                }
                com.spatialremoteassist.core.guide.MotionKind.FLIP_OVER, com.spatialremoteassist.core.guide.MotionKind.FLIP_BACK -> {
                    // An arrow travelling over the robot, side to side: "turn it over this way".
                    val a = (PI * e).toFloat()
                    val local = Vec3(0.24f * cos(a), 0.09f + 0.22f * sin(a), 0f)
                    val tangent = Vec3(-sin(a), cos(a), 0f)
                    drawArrow(viewProjection, xf(model, local), xfDir(model, tangent * -1f), teal, 0.95f, view)
                    for (k in 0..10) {
                        val b = (PI * k / 10).toFloat()
                        if (b > a) break
                        drawRipple(viewProjection, xf(model, Vec3(0.24f * cos(b), 0.09f + 0.22f * sin(b), 0f)), model, 0.12f, teal, 0.7f, view)
                    }
                }
                com.spatialremoteassist.core.guide.MotionKind.WIPE -> {
                    val sway = sin(seconds * 6f) * 0.03f
                    drawRipple(viewProjection, xf(model, motion.at + Vec3(sway, 0.004f, 0f)), model, 0.45f, teal, 0.9f, view)
                    drawRipple(viewProjection, at, model, 0.8f, teal, 0.35f, view)
                }
                com.spatialremoteassist.core.guide.MotionKind.CLEAN, com.spatialremoteassist.core.guide.MotionKind.INSPECT,
                com.spatialremoteassist.core.guide.MotionKind.PICK_UP, com.spatialremoteassist.core.guide.MotionKind.RESTART,
                com.spatialremoteassist.core.guide.MotionKind.EMPTY -> {
                    val pulse = 0.5f + 0.5f * sin(seconds * 4f)
                    drawRipple(viewProjection, at, model, 0.8f + 0.5f * pulse, red, 0.85f - 0.4f * pulse, view)
                    if (motion.kind == com.spatialremoteassist.core.guide.MotionKind.PICK_UP) drawArrow(viewProjection, xf(model, motion.at + Vec3(0f, 0.05f + 0.1f * e, 0f)), dirW, red, 0.95f, view)
                }
            }
        }
        GLES20.glDepthMask(true)
        GLES20.glDisable(GLES20.GL_BLEND)
        // For the screen: the hand and the step chip at the exact point.
        val v = lastView; val pr = lastProjection
        guideCue = if (v != null && pr != null) {
            val p = ArMath.project(at, v, pr, width, height)
            val to = ArMath.project(xf(model, motion.at + partOffset(motion, 1f).let { if (it.x == 0f && it.y == 0f && it.z == 0f) motion.dir * 0.05f else it }), v, pr, width, height)
            GuideCue(p, to, motion.kind, motion.label, e, i, step.motions.size, step.inHand)
        } else null
    }

    /**
     * The robot's 3D model, 45 cm beside the real one (on the side facing the technician, chosen
     * once), acting out the current step: the part to handle glows red and moves exactly as the
     * step says (lifted out, opened, emptied, clicked back in) or the whole model turns over.
     * Steps done with a part in the hands happen here, with the part out of the robot.
     */
    private fun drawDemo(viewProjection: FloatArray, anchorMatrix: FloatArray, eye: FloatArray, seconds: Float) {
        val step = guideStep
        if (step == null) { demoScreen = null; return }
        if (filamentGuides) {
            // Drawn by the 3D layer; only its label position is needed here.
            val v = lastView; val pr = lastProjection
            if (v != null && pr != null) {
                val top = ArMath.multiply(demoMatrix(anchorMatrix, eye), ArMath.translation(Vec3(0f, 0.32f, 0f)))
                demoScreen = ArMath.project(Vec3(top[12], top[13], top[14]), v, pr, width, height)
            }
            return
        }
        if (demoSide == 0f) {
            val inv = ArMath.invert(anchorMatrix) ?: return
            val camLocalX = inv[0] * eye[0] + inv[4] * eye[1] + inv[8] * eye[2] + inv[12]
            demoSide = if (camLocalX >= 0f) 1f else -1f
        }
        val scale = 0.8f
        val base = ArMath.multiply(anchorMatrix, ArMath.translation(Vec3(demoSide * 0.45f, 0f, 0.02f)))
        val (i, e) = if (step.motions.isEmpty()) 0 to 0f else motionNow(step)
        val motion = step.motions.getOrNull(i)
        val kind = motion?.kind
        var demo = base
        // Turning over: the model rolls about its front-back axis; flipped steps show it upside down.
        val flipAngle = when {
            kind == com.spatialremoteassist.core.guide.MotionKind.FLIP_OVER -> PI.toFloat() * e
            kind == com.spatialremoteassist.core.guide.MotionKind.FLIP_BACK -> PI.toFloat() * (1 - e)
            step.orientation == RobotOrientation.FLIPPED -> PI.toFloat()
            else -> 0f
        }
        if (flipAngle != 0f) demo = ArMath.multiply(demo, ArMath.multiply(ArMath.translation(Vec3(0f, 0.05f * scale, 0f)), ArMath.multiply(ArMath.rotationZ(flipAngle), ArMath.translation(Vec3(0f, -0.05f * scale, 0f)))))
        demo = demo.copyOf().also { Matrix.scaleM(it, 0, scale, scale, scale) }
        val teal = floatArrayOf(0.37f, 0.88f, 0.83f)
        val red = floatArrayOf(1f, 0.36f, 0.32f)
        GLES20.glEnable(GLES20.GL_BLEND)
        GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)
        GLES20.glDepthMask(false)
        shadowMesh?.let { sm ->
            val sh = base.copyOf().also { Matrix.scaleM(it, 0, scale, 1f, scale) }
            val m = FloatArray(16).also { Matrix.multiplyMM(it, 0, viewProjection, 0, sh, 0) }
            meshProgram.draw(sm, m, sh, floatArrayOf(0f, 0f, 0f), 0.6f, shadow = true)
        }
        val binParts = setOf(RobotPart.DUSTBIN, RobotPart.FILTER)
        val pulse = 0.5f + 0.5f * sin(seconds * 5f)
        for (mesh in robotMeshes) {
            val isPart = mesh.part == step.part || (step.inHand && step.part in binParts && mesh.part in binParts)
            var offset = Vec3(0f, 0f, 0f)
            var tilt: FloatArray? = null
            if (isPart && motion != null) {
                // In the hands: the bin is out of the robot, held above it; the motion happens there.
                if (step.inHand && mesh.part in binParts) offset = Vec3(0f, 0.12f, 0f)
                when (kind) {
                    com.spatialremoteassist.core.guide.MotionKind.OPEN_LID ->
                        if (mesh.part == RobotPart.FILTER) offset += Vec3(0f, 0.06f * e, 0f)
                    com.spatialremoteassist.core.guide.MotionKind.DETACH ->
                        if (mesh.part == RobotPart.FILTER) offset += Vec3(0f, 0.08f * e, -0.02f * e)
                    com.spatialremoteassist.core.guide.MotionKind.PUSH_IN ->
                        if (mesh.part == RobotPart.FILTER) offset += Vec3(0f, 0.08f * (1 - e), 0f)
                    com.spatialremoteassist.core.guide.MotionKind.EMPTY ->
                        tilt = ArMath.rotationZ(-(PI / 2.2).toFloat() * e)
                    else -> if (mesh.part == step.part) offset += partOffset(motion, e)
                }
            }
            var mm = ArMath.multiply(demo, ArMath.translation(offset))
            tilt?.let { t -> mm = ArMath.multiply(mm, ArMath.multiply(ArMath.translation(motion!!.at), ArMath.multiply(t, ArMath.translation(motion.at * -1f)))) }
            val mvp = FloatArray(16).also { Matrix.multiplyMM(it, 0, viewProjection, 0, mm, 0) }
            if (isPart) meshProgram.draw(mesh, mvp, mm, red, 0.75f + 0.2f * pulse, eye = eye, hologram = true, time = seconds)
            else meshProgram.draw(mesh, mvp, mm, teal, 0.28f, eye = eye, hologram = true, time = seconds)
        }
        GLES20.glDepthMask(true)
        GLES20.glDisable(GLES20.GL_BLEND)
        val v = lastView; val pr = lastProjection
        if (v != null && pr != null) {
            val top = ArMath.multiply(base, ArMath.translation(Vec3(0f, 0.26f, 0f)))
            demoScreen = ArMath.project(Vec3(top[12], top[13], top[14]), v, pr, width, height)
        }
    }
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
        // The digital twin's glowing edges: the real D-shaped outline at the lid and at the floor.
        topRing = RobotGeometry.outlineBand(RobotGeometry.dOutline(), 0.0f, 0.004f)
        footRing = RobotGeometry.outlineBand(RobotGeometry.dOutline(inset = -0.01f), 0.003f, 0.012f)
        pointProgram.create()
        frontArrow = RobotGeometry.arrowHead(Vec3(0f, 0f, 0.05f), Vec3(0f, 0f, 0.16f), 0.08f)
        highlightRing = RobotGeometry.floorRing(0.03f, 0.042f, floatArrayOf(1f, 0.42f, 0.37f))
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

    /**
     * Records the camera pose for a video frame captured from the screen right now, so an expert's
     * drawing on that frame is cast from where the phone actually was. Returns the frame's id.
     */
    fun markVideoFrame(): Long {
        val v = lastView ?: return latestFrameId
        val p = lastProjection ?: return latestFrameId
        synchronized(poses) {
            latestFrameId++
            poses[latestFrameId] = CameraPose(v.copyOf(), p.copyOf())
        }
        return latestFrameId
    }

    override fun onDrawFrame(gl: GL10?) {
        // An error in one frame skips that frame; it must never close the app.
        try { drawFrameSafely() } catch (t: Throwable) {
            if (t is OutOfMemoryError) System.gc()
            android.util.Log.e("ArRenderer", "Frame failed", t)
            com.spatialremoteassist.app.CrashLog.note("AR frame", t)
        }
    }

    private fun drawFrameSafely() {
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
            if (capture.maybeCapture(width, height, sink)) markVideoFrame()
        }
    }

    private fun drawScene() {
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT)
        val frame = runCatching { session.update() }.getOrNull() ?: return
        background.draw(frame)
        val camera = frame.camera

        if (resetRequested) {
            anchor?.detach(); anchor = null; resetRequested = false; taps.clear(); driveDistance = 0f
            placeLock.reset(); healLock.reset(); manualMove = false; manualTurn = false
            placedAutomatically = false; frontDetected = false; aligning = false; smoothHome = null; searchStartNs = 0L
            lockedByMarker = false; markerOverride = false; markerFloorY = null; calibrating = false; learnRequested = 0
            imageStab.reset(); depthStab.reset(); demoSide = 0f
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
        applyAdjustments(frame)
        runCatching { recordFrame(frame) }.onFailure { android.util.Log.w("ArRenderer", "Recording frame failed", it) }
        runCatching { checkMarker(frame) }
        runCatching { learnRobotTop(frame) }.onFailure { learnRequested = 0; showNote("Couldn't learn the robot this time", 4) }
        if (canAutoFind && !lockedByMarker) runFinder(frame)
        attachToFloor(frame)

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
            val pose = synchronized(poses) { poses[r.frameId] } ?: CameraPose(view, projection)
            val homePose = a?.let { smoothHome ?: homeTarget(it) }
            // A drawing that can't be placed is reported, never allowed to stop the AR view.
            runCatching { pinSketch(frame, r, pose, homePose) }.onFailure {
                android.util.Log.e("ArRenderer", "Couldn't pin drawing", it)
                onSketchMissed?.invoke()
            }
        }

        // Real objects hide the 3D model (when the phone measures depth); nothing else is occluded.
        meshProgram.depth = if (drawVirtualRobot) depth else null
        if (a == null) {
            smoothHome = null
            meshProgram.depth = null
            runCatching { updateFloorDots(camera.pose.ty()) }
            drawScan(viewProjection, seconds)
            drawSketches(viewProjection, view, seconds)
            if (!drawVirtualRobot) {
                // Real robot: the marker locks it at once; depth (when the phone has it) finds an
                // unmarked robot; a tap is always available.
                if (canAutoFind) drawCandidate(viewProjection, view, seconds)
                if (searchStartNs == 0L) searchStartNs = now
                val floorKnown = floorHeight(camera.pose.ty()) != null || finderFloorY != null
                val hint = when {
                    now < noteUntilNs -> note
                    placeLock.candidate != null -> "${spec.model} found · hold steady"
                    !floorKnown -> "Move the tablet slowly from side to side over the floor around the robot"
                    !robotLearned -> "Now look down at the robot and tap the middle of its lid"
                    now - searchStartNs > 8_000_000_000L -> "Not recognised yet? Tap the middle of the robot's top"
                    else -> null
                }
                _overlay.value = OverlayFrame(
                    TrackingUi.SEARCHING, hint, debug = diagnostics(camera.pose.ty()),
                    scanStep = if (floorKnown) 2 else 1,
                    floorProgress = if (floorKnown) 1f else (floorArea / 0.5f).coerceIn(0f, 0.95f),
                    robotProgress = placeLock.progress,
                )
            } else {
                _overlay.value = OverlayFrame(if (floorFound) TrackingUi.READY_TO_PLACE else TrackingUi.FIND_FLOOR)
            }
            return
        }

        // Animate turning the robot over.
        val target = if (targetOrientation == RobotOrientation.FLIPPED) PI.toFloat() else 0f
        val step = PI.toFloat() * dt / 0.9f
        flipAngle = if (abs(target - flipAngle) <= step) target else flipAngle + step * Math.signum(target - flipAngle)
        val flipping = flipAngle != target

        val home = smoothedHome(a)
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
            // The guides sit on the real robot: depth would hide them behind the robot itself.
            meshProgram.depth = null
            drawRealRobotGuides(viewProjection, anchorMatrix, view, seconds, model, floatArrayOf(camera.pose.tx(), camera.pose.ty(), camera.pose.tz()))
        }

        // The 3D guidance layer (Filament) uses this frame's exact camera and the robot's frame.
        guidance?.let { g ->
            val est = frame.lightEstimate
            val light = if (est.state == com.google.ar.core.LightEstimate.State.VALID) est.pixelIntensity else 0.5f
            g.frame = GuideFrame(view.copyOf(), projection.copyOf(), anchorMatrix.copyOf(), demoMatrix(anchorMatrix, floatArrayOf(camera.pose.tx(), camera.pose.ty(), camera.pose.tz())), light)
        }

        // Step-by-step repair guidance acted out on the robot.
        meshProgram.depth = null
        runCatching { drawGuide(viewProjection, model, floatArrayOf(camera.pose.tx(), camera.pose.ty(), camera.pose.tz()), view) }
            .onFailure { android.util.Log.w("ArRenderer", "Guide drawing failed", it) }

        // Drawings lie on real surfaces; depth noise there only makes them flicker.
        drawSketches(viewProjection, view, seconds)

        val orientation = targetOrientation
        while (true) {
            val (u, v, label) = markRequests.poll() ?: break
            if (flipping) continue
            ArMath.screenToRobot(u, v, view, projection, anchorMatrix, orientation)?.let { p -> onMark?.invoke(p, label) }
        }
        val hidden = RobotPart.entries.filterNot { faceVisible(it, orientation) }.toSet()
        val parts = if (flipping) emptyMap() else RobotPart.entries.associateWith { part ->
            val local = if (part in hidden) part.local.copy(y = if (orientation == RobotOrientation.UPRIGHT) ArMath.BODY_TOP_M else 0f) else part.local
            ArMath.project(ArMath.robotToWorld(anchorMatrix, local, orientation), view, projection, width, height)
        }
        val markPoints = if (flipping) emptyMap() else marks.mapValues { (_, p) ->
            ArMath.project(ArMath.robotToWorld(anchorMatrix, p, orientation), view, projection, width, height)
        }
        val centre = ArMath.project(ArMath.robotToWorld(anchorMatrix, Vec3(0f, h, 0f), RobotOrientation.UPRIGHT), view, projection, width, height)
        val hud = ArMath.project(ArMath.robotToWorld(anchorMatrix, Vec3(0f, 0.34f, 0f), RobotOrientation.UPRIGHT), view, projection, width, height)
        val placedHint = when {
            System.nanoTime() < noteUntilNs -> note
            aligning && placedAutomatically -> "Robot found · twist with two fingers so the arrow points to its front, then Lock"
            aligning -> "Drag to move · twist with two fingers so the arrow points to the robot's front · then Lock"
            else -> null
        }
        _overlay.value = OverlayFrame(TrackingUi.PLACED, placedHint, parts, hidden, markPoints, centre, flipping, hud, demo = demoScreen, guide = guideCue)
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

    /** Height of the floor: the lowest tracked upward-facing plane below the camera. */
    private fun floorHeight(cameraY: Float): Float? = session.getAllTrackables(Plane::class.java)
        .filter { it.trackingState == TrackingState.TRACKING && it.type == Plane.Type.HORIZONTAL_UPWARD_FACING && it.centerPose.ty() < cameraY - 0.3f }
        .minByOrNull { it.centerPose.ty() }?.centerPose?.ty()

    private fun screenRay(x: Float, y: Float): Pair<Vec3, Vec3>? {
        val v = lastView ?: return null
        val p = lastProjection ?: return null
        return Sketching.worldRay(com.spatialremoteassist.core.session.ScreenPt(x / width, y / height), CameraPose(v, p))
    }

    private fun placeAnchor(frame: com.google.ar.core.Frame, x: Float, y: Float) {
        val cam = frame.camera.pose
        val camPos = Vec3(cam.tx(), cam.ty(), cam.tz())
        val centre: Vec3 = if (!drawVirtualRobot) {
            // Real robot: the tap is on the robot's top, so meet the ray with the top's plane,
            // not the floor behind the robot.
            val (o, d) = screenRay(x, y) ?: return
            // Floor from a plane or the depth map; failing that, what the tap hit is the lid.
            val floorY = floorHeight(cam.ty()) ?: finderFloorY
                ?: frame.hitTest(x, y).firstOrNull()?.hitPose?.ty()?.minus(spec.topHeightM)
                ?: (cam.ty() - 1.0f) // last resort: the tablet held about a metre above the floor
            RobotAlignment.centreFromTap(o, d, floorY) ?: return
        } else {
            val hit = frame.hitTest(x, y).firstOrNull { h ->
                when (val t = h.trackable) {
                    is Plane -> t.type == Plane.Type.HORIZONTAL_UPWARD_FACING && t.isPoseInPolygon(h.hitPose)
                    is Point -> t.orientationMode == Point.OrientationMode.ESTIMATED_SURFACE_NORMAL
                    else -> false
                }
            } ?: return
            Vec3(hit.hitPose.tx(), hit.hitPose.ty(), hit.hitPose.tz())
        }
        // Face the robot's front towards the camera to start; the technician twists to match.
        robotYaw = RobotAlignment.yawToward(centre, camPos)
        anchor = session.createAnchor(Pose(floatArrayOf(centre.x, centre.y, centre.z), RobotAlignment.yawQuat(robotYaw)))
        aligning = !drawVirtualRobot
    }

    /** Moves / rotates the anchored robot frame while the technician fits it to the real robot. */
    private fun applyAdjustments(frame: com.google.ar.core.Frame) {
        if (adjustments.isEmpty()) return
        if (lockedByMarker) detachFromMarker()
        val a = anchor ?: run { adjustments.clear(); return }
        val v = lastView ?: return
        val p = lastProjection ?: return
        var dx = 0f; var dy = 0f; var deg = 0f
        while (true) { val (x, y, r) = adjustments.poll() ?: break; dx += x; dy += y; deg += r }
        val pose = a.pose
        var centre = Vec3(pose.tx(), pose.ty(), pose.tz())
        if (dx != 0f || dy != 0f) manualMove = true
        if (deg != 0f) manualTurn = true
        if (dx != 0f || dy != 0f) {
            // Where the centre of the robot's top is on screen now, moved by the drag.
            val top = ArMath.project(centre + Vec3(0f, RobotAlignment.TOP_HEIGHT_M, 0f), v, p, width, height)
            if (top.visible) {
                val ray = screenRay(top.x + dx, top.y + dy)
                if (ray != null) RobotAlignment.centreFromTap(ray.first, ray.second, centre.y)?.let { centre = it }
            }
        }
        if (deg != 0f) {
            // Turn the way the fingers turned, whatever angle the phone looks from.
            fun screenAngle(yaw: Float): Float {
                val c = ArMath.project(centre, v, p, width, height)
                val f = ArMath.project(centre + Vec3(kotlin.math.sin(yaw) * 0.2f, 0f, kotlin.math.cos(yaw) * 0.2f), v, p, width, height)
                return atan2(f.y - c.y, f.x - c.x)
            }
            val sign = Math.signum(screenAngle(robotYaw + 0.05f) - screenAngle(robotYaw)).takeIf { it != 0f } ?: 1f
            robotYaw += Math.toRadians(deg.toDouble()).toFloat() * sign
        }
        val next = session.createAnchor(Pose(floatArrayOf(centre.x, centre.y, centre.z), RobotAlignment.yawQuat(robotYaw)))
        a.detach()
        anchor = next
    }

    /** Real robot: outline hugging its top and footprint, a front arrow, and pulsing rings on parts. */
    private fun drawRealRobotGuides(
        viewProjection: FloatArray, anchorMatrix: FloatArray, view: FloatArray, seconds: Float,
        model: FloatArray, eye: FloatArray,
    ) {
        val pulse = 0.5f + 0.5f * sin(seconds * 4f)
        val mvpAnchor = FloatArray(16).also { Matrix.multiplyMM(it, 0, viewProjection, 0, anchorMatrix, 0) }
        val teal = floatArrayOf(0.37f, 0.88f, 0.83f)
        blend(true)
        val strong = aligning
        // The real robot stays clearly visible: only a thin line along its edge shows it's locked.
        // The 3D model stands beside it as a demonstrator of the current step.
        drawDemo(viewProjection, anchorMatrix, eye, seconds)
        topRing?.let {
            val top = ArMath.multiply(model, ArMath.translation(Vec3(0f, spec.topHeightM + 0.002f, 0f)))
            val m = FloatArray(16).also { x -> Matrix.multiplyMM(x, 0, viewProjection, 0, top, 0) }
            meshProgram.draw(it, m, top, teal, if (strong) 0.6f + 0.35f * pulse else 0.55f, flat = true, view = view)
            if (strong) frontArrow?.let { fa -> meshProgram.draw(fa, m, top, teal, 0.95f, flat = true, view = view) }
        }
        if (strong) footRing?.let { meshProgram.draw(it, mvpAnchor, anchorMatrix, teal, 0.5f, flat = true, view = view) }
        // Fault and focus parts: pulsing rings where the part is (on the top for parts underneath).
        val ring = highlightRing
        if (ring != null && !strong) {
            for (part in faultParts + warnParts) {
                val visibleFace = when (part.side) {
                    com.spatialremoteassist.core.model.PartSide.TOP -> targetOrientation == RobotOrientation.UPRIGHT
                    com.spatialremoteassist.core.model.PartSide.BOTTOM -> targetOrientation == RobotOrientation.FLIPPED
                    com.spatialremoteassist.core.model.PartSide.FRONT -> true
                }
                val local = if (visibleFace) part.local else part.local.copy(y = ArMath.BODY_TOP_M)
                val w = ArMath.robotToWorld(anchorMatrix, local, targetOrientation)
                val scale = 1f + 0.35f * pulse
                // A flat ring in world space just above the part, growing and fading.
                val model = ArMath.multiply(
                    ArMath.translation(Vec3(w.x, w.y + 0.004f, w.z)),
                    floatArrayOf(scale, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, scale, 0f, 0f, 0f, 0f, 1f),
                )
                val m = FloatArray(16).also { x -> Matrix.multiplyMM(x, 0, viewProjection, 0, model, 0) }
                val c = if (part in faultParts) floatArrayOf(1f, 0.42f, 0.37f) else floatArrayOf(1f, 0.77f, 0.42f)
                meshProgram.draw(ring, m, model, c, 0.9f - 0.4f * pulse, flat = true, view = view)
                // A 3D arrow bobbing above the part to work on: "here".
                val pinMesh = pin
                if (part in faultParts && pinMesh != null) {
                    val bob = 0.045f + 0.018f * sin(seconds * 3.2f)
                    val pinModel = ArMath.translation(Vec3(w.x, w.y + bob, w.z))
                    val pm = FloatArray(16).also { x -> Matrix.multiplyMM(x, 0, viewProjection, 0, pinModel, 0) }
                    meshProgram.draw(pinMesh, pm, pinModel, c, 0.95f, flat = true, view = view)
                }
            }
        }
        blend(false)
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
