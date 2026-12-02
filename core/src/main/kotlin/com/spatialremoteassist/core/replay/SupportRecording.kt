package com.spatialremoteassist.core.replay

import com.spatialremoteassist.core.ar.AnchorStabilizer
import com.spatialremoteassist.core.ar.DepthCloud
import com.spatialremoteassist.core.ar.RobotFinder
import com.spatialremoteassist.core.ar.RobotLock
import com.spatialremoteassist.core.ar.RobotPlacement
import com.spatialremoteassist.core.ar.RobotShape
import com.spatialremoteassist.core.ar.RobotSpec
import com.spatialremoteassist.core.model.Vec3
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlin.math.cos
import kotlin.math.sin

/**
 * A "Record for support" file: a few seconds of what the AR saw, so a problem in the field can be
 * replayed and fixed away from the device. A zip with, per frame: the camera image (JPEG, camera
 * sensor orientation), the depth map (16-bit millimetres, little endian) and [FrameMeta] (camera
 * pose and lens, both as ARCore gave them).
 */
object SupportRecording {
    @Serializable
    data class Header(val device: String, val app: String, val robot: String, val note: String = "")

    @Serializable
    data class FrameMeta(
        val index: Int,
        val timeMs: Long,
        /** Camera.getPose() as a column-major 4x4 (OpenGL camera: +X right, +Y up, -Z forward). */
        val cameraPose: List<Float>,
        /** Lens of the camera image: focal length and principal point in its pixels. */
        val fx: Float, val fy: Float, val cx: Float, val cy: Float,
        val imageWidth: Int, val imageHeight: Int,
        val depthWidth: Int = 0, val depthHeight: Int = 0,
        /** Floor height from ARCore's planes, when known. */
        val floorY: Float? = null,
        /** What the app had placed at that moment (x, y, z, yaw), if anything. */
        val placed: List<Float>? = null,
    )

    val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    class Writer(out: OutputStream, header: Header) : AutoCloseable {
        private val zip = ZipOutputStream(out)
        var frames = 0
            private set

        init { put("header.json", json.encodeToString(Header.serializer(), header).toByteArray()) }

        fun frame(meta: FrameMeta, jpeg: ByteArray, depthMm: ShortArray?) {
            val n = "%05d".format(meta.index)
            put("frames/$n.json", json.encodeToString(FrameMeta.serializer(), meta).toByteArray())
            put("frames/$n.jpg", jpeg)
            if (depthMm != null) {
                val b = ByteBuffer.allocate(depthMm.size * 2).order(ByteOrder.LITTLE_ENDIAN)
                depthMm.forEach { b.putShort(it) }
                put("frames/$n.depth", b.array())
            }
            frames++
        }

        private fun put(name: String, bytes: ByteArray) {
            zip.putNextEntry(ZipEntry(name)); zip.write(bytes); zip.closeEntry()
        }

        override fun close() = zip.close()
    }

    class Frame(val meta: FrameMeta, val jpeg: ByteArray, val depthMm: ShortArray?)

    fun read(file: File): Pair<Header, List<Frame>> = ZipFile(file).use { z ->
        fun bytes(name: String): ByteArray? = z.getEntry(name)?.let { e -> z.getInputStream(e).use(InputStream::readBytes) }
        val header = json.decodeFromString(Header.serializer(), String(bytes("header.json") ?: error("not a support recording")))
        val names = z.entries().toList().map { it.name }.filter { it.startsWith("frames/") && it.endsWith(".json") }.sorted()
        header to names.map { n ->
            val base = n.removeSuffix(".json")
            val meta = json.decodeFromString(FrameMeta.serializer(), String(bytes(n)!!))
            val depth = bytes("$base.depth")?.let { raw ->
                val b = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
                ShortArray(raw.size / 2) { b.short }
            }
            Frame(meta, bytes("$base.jpg") ?: ByteArray(0), depth)
        }
    }
}

/**
 * Replays a support recording through the app's own AR logic (depth to points, robot finder,
 * placement lock and stabilizer) and reports what it would have done, frame by frame.
 */
object SupportReplay {
    data class FrameResult(
        val index: Int,
        val points: Int,
        val detection: RobotFinder.Detection?,
        val miss: RobotFinder.Miss?,
        val placement: RobotPlacement?,
        /** The robot's lid outline in camera-image pixels (for drawing), when placed. */
        val outline: List<Pair<Float, Float>>,
        /** Raised depth points in image pixels (the robot scan), while not yet placed. */
        val scan: List<Pair<Float, Float>>,
    )

    fun run(frames: List<SupportRecording.Frame>, spec: RobotSpec = RobotSpec.POWERBOT): List<FrameResult> {
        val lock = RobotLock(needed = 3, agreeM = 0.05f)
        val stab = AnchorStabilizer(moveM = 0.06f, turnRad = 0.3f, needed = 6, firstNeeded = 1)
        return frames.map { f ->
            val m = f.meta
            val pose = m.cameraPose.toFloatArray()
            val lens = DepthCloud.Lens(m.fx, m.fy, m.cx, m.cy)
            val depth = f.depthMm
            val points = if (depth != null && m.depthWidth > 0) {
                val dl = lens.scaledTo(m.imageWidth, m.imageHeight, m.depthWidth, m.depthHeight)
                DepthCloud.unproject(m.depthWidth, m.depthHeight, dl, pose) { u, v -> depth[v * m.depthWidth + u].toInt() and 0xFFFF }
            } else emptyList()
            val cam = Vec3(pose[12], pose[13], pose[14])
            val r = RobotFinder.search(points, cam.y, spec, m.floorY, near = stab.placement?.let { Vec3(it.x, it.y, it.z) }, camera = cam)
            val d = r.detection
            if (stab.placement == null) {
                lock.offer(d)?.let { s -> stab.set(RobotPlacement(s.centre.x, s.floorY, s.centre.z, s.yaw ?: 0f)) }
            } else if (d != null) {
                stab.offer(RobotPlacement(d.centre.x, d.floorY, d.centre.z, d.yaw ?: stab.placement!!.yaw))
            }
            val placed = stab.placement
            val inv = invert(pose)
            fun toImage(w: Vec3): Pair<Float, Float>? {
                val x = inv[0] * w.x + inv[4] * w.y + inv[8] * w.z + inv[12]
                val y = inv[1] * w.x + inv[5] * w.y + inv[9] * w.z + inv[13]
                val z = inv[2] * w.x + inv[6] * w.y + inv[10] * w.z + inv[14]
                if (z > -0.05f) return null
                val depthM = -z
                return (m.cx + m.fx * x / depthM) to (m.cy - m.fy * y / depthM)
            }
            val outline = placed?.let { p ->
                RobotShape.outline().mapNotNull { o ->
                    val c = cos(p.yaw); val s = sin(p.yaw)
                    // Robot frame to world: rotate about +Y by yaw (front +Z), then move.
                    toImage(Vec3(p.x + c * o[0] + s * o[1], p.y + spec.topHeightM, p.z - s * o[0] + c * o[1]))
                }
            }.orEmpty()
            val floor = r.floorY
            val scan = if (placed == null && floor != null) {
                points.filter { it.y - floor in 0.02f..0.3f }.let { raised ->
                    raised.filterIndexed { i, _ -> i % maxOf(1, raised.size / 1500) == 0 }.mapNotNull { toImage(it) }
                }
            } else emptyList()
            FrameResult(m.index, points.size, d, r.miss, placed, outline, scan)
        }
    }

    /** Inverse of a rigid camera pose (rotation + translation). */
    fun invert(m: FloatArray): FloatArray {
        val r = FloatArray(16)
        for (i in 0..2) for (j in 0..2) r[i * 4 + j] = m[j * 4 + i]
        for (i in 0..2) r[12 + i] = -(r[i] * m[12] + r[4 + i] * m[13] + r[8 + i] * m[14])
        r[15] = 1f
        return r
    }
}
